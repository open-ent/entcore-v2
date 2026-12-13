package org.entcore.workspace;

import fr.wseduc.mongodb.MongoDb;
import fr.wseduc.webutils.Either;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.unit.Async;
import io.vertx.ext.unit.TestContext;
import io.vertx.ext.unit.junit.VertxUnitRunner;
import org.entcore.common.folders.FolderManager;
import org.entcore.common.folders.QuotaService;
import org.entcore.common.folders.impl.DocumentHelper;
import org.entcore.common.notification.TimelineHelper;
import org.entcore.common.share.ShareService;
import org.entcore.common.storage.Storage;
import org.entcore.common.storage.StorageFactory;
import org.entcore.common.storage.impl.MongoDBApplicationStorage;
import org.entcore.common.user.UserInfos;
import org.entcore.test.TestHelper;
import org.entcore.workspace.dao.DocumentDao;
import org.entcore.workspace.service.WorkspaceService;
import org.entcore.workspace.service.impl.DefaultQuotaService;
import org.entcore.workspace.service.impl.DefaultWorkspaceService;
import org.junit.BeforeClass;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.Neo4jContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;

/**
 * Joindre un document de l'espace documentaire à une ressource d'application (séance du cahier de
 * textes…) passe par {@code POST /workspace/documents/transfer} : le document privé est copié en
 * document protégé appartenant à l'usager. La copie doit compter dans son stockage, puisque sa
 * suppression l'en retire ; sinon le compteur dérive vers le bas à chaque cycle joindre/supprimer.
 */
@RunWith(VertxUnitRunner.class)
public class TransferQuotaTest {
    private static final TestHelper test = TestHelper.helper();
    /**
     * Neo4j 3.1 sans le {@code cypher.default_language_version=2.3} de
     * {@code DatabaseTestHelper.createNeo4jContainer()} : Cypher 2.3 ignore les paramètres
     * {@code $x}, qu'emploient désormais les requêtes du quota.
     */
    @ClassRule
    public static Neo4jContainer<?> neo4jContainer = new Neo4jContainer<>(DockerImageName.parse("neo4j:3.1"))
            .withoutAuthentication();
    @ClassRule
    public static MongoDBContainer mongoContainer = test.database().createMongoContainer();
    private static Storage storage;
    private static QuotaService quotaService;
    private static WorkspaceService workspaceService;

    private static final long QUOTA = 10_000_000L;
    private static final long INITIAL_STORAGE = 1_000L;

    @BeforeClass
    public static void setUp(TestContext context) throws Exception {
        test.database().initNeo4j(context, neo4jContainer);
        test.database().initMongo(context, mongoContainer);
        final ShareService shareService = test.share().createMongoShareService(context,
                DocumentDao.DOCUMENTS_COLLECTION);
        final String storagePath = Files.createTempDirectory("transfer-quota").toString();
        final Async async = context.async();
        StorageFactory.build(test.vertx(), new JsonObject().put("file-system", new JsonObject().put("path", storagePath)),
                new MongoDBApplicationStorage(DocumentDao.DOCUMENTS_COLLECTION, Workspace.class.getSimpleName()))
            .onSuccess(storageFactory -> {
                storage = storageFactory.getStorage();
                final String imageResizerAddress = "wse.image.resizer";
                final FolderManager folderManager = FolderManager.mongoManager(DocumentDao.DOCUMENTS_COLLECTION, storage,
                        test.vertx(), shareService, imageResizerAddress, false);
                quotaService = new DefaultQuotaService(false,
                        new TimelineHelper(test.vertx(), test.vertx().eventBus(), new JsonObject()));
                workspaceService = new DefaultWorkspaceService(storage, MongoDb.getInstance(), 80, imageResizerAddress,
                        quotaService, folderManager, test.vertx(), shareService, false);
                final UserInfos user = test.http().sessionUser();
                test.directory().createActiveUser(user)
                    .compose(v -> test.userbook().setQuotaForUserId(user.getUserId(), QUOTA))
                    .onComplete(context.asyncAssertSuccess(r -> async.complete()));
            })
            .onFailure(context::fail);
    }

    private Future<Long> storageOf(String userId) {
        final Promise<Long> promise = Promise.promise();
        quotaService.quotaAndUsage(userId, (Either<String, JsonObject> r) -> {
            if (r.isRight()) {
                promise.complete(r.right().getValue().getLong("storage", 0L));
            } else {
                promise.fail(r.left().getValue());
            }
        });
        return promise.future();
    }

    /** Un document privé de l'usager, avec son fichier réellement écrit dans le stockage. */
    private Future<JsonObject> privateDocument(UserInfos user, String name, int size) {
        final Promise<JsonObject> written = Promise.promise();
        final byte[] bytes = new byte[size];
        java.util.Arrays.fill(bytes, (byte) 'a');
        storage.writeBuffer(Buffer.buffer(bytes), "text/plain", name, written::complete);
        return written.future().compose(uploaded -> {
            final JsonObject doc = new JsonObject()
                    .put("name", name)
                    .put("file", uploaded.getString("_id"))
                    .put("metadata", uploaded.getJsonObject("metadata"));
            final Promise<JsonObject> added = Promise.promise();
            workspaceService.addFile(Optional.empty(), doc, user.getUserId(), user.getUsername(), added);
            return added.future();
        });
    }

    @Test
    public void transferredCopyCountsInStorageAndDeletionGivesItBack(TestContext context) {
        final Async async = context.async();
        final UserInfos user = test.http().sessionUser();
        final int size = 6_353;
        final long[] copySize = new long[1];
        final String[] copyId = new String[1];
        test.userbook().setStorageForUser(user.getUserId(), INITIAL_STORAGE)
            .compose(r -> privateDocument(user, "fiche.txt", size))
            .compose(original -> {
                context.assertEquals((long) size, DocumentHelper.getFileSize(original));
                return workspaceService.transferAll(Collections.singletonList(DocumentHelper.getId(original)),
                        Optional.of("diary"), WorkspaceService.Visibility.PROTECTED, user)
                    .map(result -> {
                        context.assertEquals(1, result.size());
                        final JsonObject copy = result.getJsonObject(0);
                        context.assertNotNull(copy, "la copie protégée doit être créée");
                        context.assertNotEquals(DocumentHelper.getId(original), DocumentHelper.getId(copy));
                        context.assertTrue(copy.getBoolean("protected", false));
                        context.assertEquals(user.getUserId(), DocumentHelper.getOwner(copy));
                        copyId[0] = DocumentHelper.getId(copy);
                        copySize[0] = DocumentHelper.getFileSize(copy);
                        return copy;
                    });
            })
            .compose(copy -> storageOf(user.getUserId()))
            .compose(afterTransfer -> {
                // Le fichier d'origine n'est pas recompté (on a posé le compteur à la main) ;
                // la copie, elle, s'ajoute.
                context.assertEquals(INITIAL_STORAGE + copySize[0], afterTransfer,
                        "la copie protégée doit être ajoutée au stockage de l'usager");
                final Promise<JsonArray> deleted = Promise.promise();
                workspaceService.deleteAll(new HashSet<>(Collections.singletonList(copyId[0])), user, deleted);
                return deleted.future();
            })
            .compose(deleted -> storageOf(user.getUserId()))
            .onComplete(context.asyncAssertSuccess(afterDelete -> {
                context.assertEquals(INITIAL_STORAGE, afterDelete,
                        "supprimer la copie doit ramener le compteur à sa valeur d'avant le transfert");
                async.complete();
            }));
    }

    @Test
    public void transferOfAnAlreadyProtectedDocumentDoesNotCountTwice(TestContext context) {
        final Async async = context.async();
        final UserInfos user = test.http().sessionUser();
        final long[] before = new long[1];
        privateDocument(user, "deja-protege.txt", 2_000)
            .compose(original -> {
                // Premier transfert : on obtient un document protégé…
                return workspaceService.transferAll(Collections.singletonList(DocumentHelper.getId(original)),
                        Optional.of("diary"), WorkspaceService.Visibility.PROTECTED, user);
            })
            .compose(first -> storageOf(user.getUserId()).map(s -> {
                before[0] = s;
                return first.getJsonObject(0);
            }))
            // … dont le transfert vers la même visibilité ne copie rien.
            .compose(protectedDoc -> workspaceService.transferAll(
                    Collections.singletonList(DocumentHelper.getId(protectedDoc)),
                    Optional.of("diary"), WorkspaceService.Visibility.PROTECTED, user))
            .compose(second -> storageOf(user.getUserId()))
            .onComplete(context.asyncAssertSuccess(after -> {
                context.assertEquals(before[0], after);
                async.complete();
            }));
    }
}
