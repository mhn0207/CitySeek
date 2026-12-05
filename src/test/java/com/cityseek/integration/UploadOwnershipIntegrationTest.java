package com.cityseek.integration;

import com.cityseek.dto.UserDTO;
import com.cityseek.entity.UploadFile;
import com.cityseek.exception.BusinessException;
import com.cityseek.exception.ForbiddenException;
import com.cityseek.security.UserRole;
import com.cityseek.service.UploadFileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.upload-cleanup-interval=1h")
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
class UploadOwnershipIntegrationTest extends ContainerIntegrationTest {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9ZL9sAAAAASUVORK5CYII=");

    @Autowired
    private UploadFileService uploadFileService;

    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mvc;
    @Value("${app.upload-dir}")
    private Path uploadRoot;

    @Test
    void staleOwnerDeleteCannotRemoveAnImageBoundByAnotherTransaction() {
        String path = uploadFileService.uploadBlogImage(image("concurrent.png"), 1L);
        TransactionTemplate reader = new TransactionTemplate(transactionManager);
        reader.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        try {
            assertThrows(BusinessException.class, () -> reader.executeWithoutResult(status -> {
                assertEquals(UploadFile.TEMPORARY, uploadFileService.query().eq("path", path).one().getStatus());
                CompletableFuture.runAsync(() -> uploadFileService.bindBlogImages(path, 1L))
                        .orTimeout(10, TimeUnit.SECONDS).join();
                uploadFileService.deleteBlogImage(path, user(1L, UserRole.USER));
            }));
            assertEquals(UploadFile.BOUND, uploadFileService.query().eq("path", path).one().getStatus());
        } finally {
            uploadFileService.deleteBlogImage(path, user(2L, UserRole.ADMIN));
        }
    }

    @Test
    void enforcesOwnerAndBoundImageDeletionRules() {
        assertThrows(IllegalArgumentException.class, () -> uploadFileService.deleteBlogImage(
                "/blogs/../outside.png", user(2L, UserRole.ADMIN)));
        String temporary = uploadFileService.uploadBlogImage(image("temporary.png"), 1L);
        UserDTO stranger = user(2L, UserRole.USER);
        assertThrows(ForbiddenException.class,
                () -> uploadFileService.deleteBlogImage(temporary, stranger));
        uploadFileService.deleteBlogImage(temporary, user(1L, UserRole.USER));

        String bound = uploadFileService.uploadBlogImage(image("bound.png"), 1L);
        uploadFileService.bindBlogImages(bound, 1L);
        assertThrows(BusinessException.class,
                () -> uploadFileService.deleteBlogImage(bound, user(1L, UserRole.USER)));
        uploadFileService.deleteBlogImage(bound, user(2L, UserRole.ADMIN));
    }

    @Test
    void hidesDeletedBytesAndRetriesFromTheDatabaseAfterFilesystemRecovery() throws Exception {
        String path = uploadFileService.uploadBlogImage(image("cleanup.png"), 1L);
        Path target = uploadRoot.resolve(path.substring("/blogs/".length()));
        Path saved = target.resolveSibling(target.getFileName() + ".saved");
        mvc.perform(get(path)).andExpect(status().isOk());

        // Swap in a non-empty directory after the ownership check but before commit.
        // This produces a real, platform-independent failure at the physical cleanup step.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            uploadFileService.deleteBlogImage(path, user(1L, UserRole.USER));
            try {
                Files.move(target, saved);
                Files.createDirectory(target);
                Files.createFile(target.resolve("busy"));
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        });
        assertTrue(jdbc.queryForObject("SELECT cleanup_after IS NOT NULL FROM tb_upload_file WHERE path = ?",
                Boolean.class, path));
        // A second, already committed deletion must progress while the earlier file stays busy.
        String next = uploadFileService.uploadBlogImage(image("next.png"), 1L);
        jdbc.update("""
                UPDATE tb_upload_file SET status = ?, cleanup_after = CURRENT_TIMESTAMP(3) WHERE path = ?
                """, UploadFile.DELETED, next);
        jdbc.update("UPDATE tb_upload_file SET cleanup_after = CURRENT_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE path = ?", path);
        uploadFileService.retryDueDeletions();
        assertTrue(jdbc.queryForObject("""
                SELECT cleanup_after > CURRENT_TIMESTAMP(3) FROM tb_upload_file WHERE path = ?
                """, Boolean.class, path));
        assertFalse(Files.exists(uploadRoot.resolve(next.substring("/blogs/".length()))));
        Files.delete(target.resolve("busy"));
        Files.delete(target);
        Files.move(saved, target);
        try {
            assertTrue(Files.isRegularFile(target));
            mvc.perform(get(path)).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorMsg").value("资源不存在"));

            jdbc.update("UPDATE tb_upload_file SET cleanup_after = CURRENT_TIMESTAMP(3) WHERE path = ?", path);
            uploadFileService.retryDueDeletions();
            assertFalse(Files.exists(target));
            mvc.perform(get(path)).andExpect(status().isNotFound());
            // A crash between unlink and acknowledgement leaves the same state as this marker.
            jdbc.update("UPDATE tb_upload_file SET cleanup_after = CURRENT_TIMESTAMP(3) WHERE path = ?", path);
            uploadFileService.retryDueDeletions();
            assertEquals(0, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM tb_upload_file WHERE path = ? AND cleanup_after IS NOT NULL
                    """, Integer.class, path));
        } finally {
            Files.deleteIfExists(target);
        }
    }

    @Test
    void rolledBackDeletionKeepsImageAndLegacyResourcesRemainReadable() throws Exception {
        Files.createDirectories(uploadRoot);
        Path legacy = Files.createTempFile(uploadRoot, "legacy-", ".png");
        String path = uploadFileService.uploadBlogImage(image("rollback.png"), 1L);
        try {
            Files.write(legacy, PNG);
            mvc.perform(get("/blogs/" + legacy.getFileName())).andExpect(status().isOk());
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                uploadFileService.deleteBlogImage(path, user(1L, UserRole.USER));
                status.setRollbackOnly();
            });
            uploadFileService.retryDueDeletions();
            assertEquals(UploadFile.TEMPORARY, uploadFileService.query().eq("path", path).one().getStatus());
            mvc.perform(get(path)).andExpect(status().isOk());
        } finally {
            Files.deleteIfExists(legacy);
            uploadFileService.deleteBlogImage(path, user(1L, UserRole.USER));
        }
    }

    private MockMultipartFile image(String name) {
        return new MockMultipartFile("file", name, "image/png", PNG);
    }

    private UserDTO user(long id, UserRole role) {
        UserDTO user = new UserDTO();
        user.setId(id);
        user.setRole(role);
        return user;
    }
}
