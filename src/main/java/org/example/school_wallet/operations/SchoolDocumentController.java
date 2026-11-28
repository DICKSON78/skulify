package org.example.school_wallet.operations;

import com.skulify.pocketmoney.common.PocketMoneyHashes;
import com.skulify.pocketmoney.ledger.IdempotencyKeyRepository;
import com.skulify.pocketmoney.ledger.IdempotencyKeyService;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.example.school_wallet.academic.CrudService;
import org.example.school_wallet.common.error.Errors;
import org.example.school_wallet.security.CurrentUser;
import org.example.school_wallet.security.ResourceAccessPolicy;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Upload, list metadata through generic CRUD, and download stored documents. */
@RestController
@RequestMapping("/api/v1/school-documents")
public class SchoolDocumentController {

    private static final String IDEMPOTENCY_SCOPE = "SCHOOL_DOCUMENT_UPLOAD";

    private final CrudService crud;
    private final ResourceAccessPolicy policy;
    private final SchoolDocumentStorage storage;
    private final EntityManager em;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final IdempotencyKeyService idempotencyKeyService;

    public SchoolDocumentController(
            CrudService crud,
            ResourceAccessPolicy policy,
            SchoolDocumentStorage storage,
            EntityManager em,
            IdempotencyKeyRepository idempotencyKeys,
            IdempotencyKeyService idempotencyKeyService) {
        this.crud = crud;
        this.policy = policy;
        this.storage = storage;
        this.em = em;
        this.idempotencyKeys = idempotencyKeys;
        this.idempotencyKeyService = idempotencyKeyService;
    }

    @PostMapping("/upload")
    public Map<String, Object> upload(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestParam("file") MultipartFile file,
            @RequestParam("title") String title,
            @RequestParam(value = "category", defaultValue = "GENERAL") String category,
            @RequestParam(value = "description", required = false) String description,
            @RequestParam(value = "documentDate", required = false) String documentDate) {
        policy.require("school-documents", ResourceAccessPolicy.Action.CREATE);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw Errors.badRequest("IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        if (file == null || file.isEmpty()) {
            throw Errors.badRequest("EMPTY_FILE", "Choose a file to upload");
        }
        if (title == null || title.isBlank()) {
            throw Errors.badRequest("TITLE_REQUIRED", "Document title is required");
        }

        var user = CurrentUser.require();
        String requestHash = fingerprint(idempotencyKey, user.tenantId(), file, title,
                category, description, documentDate);
        UUID referenceSeed = UUID.nameUUIDFromBytes((
                "SCHOOL_DOCUMENT|" + user.tenantId() + "|" + idempotencyKey)
                        .getBytes(StandardCharsets.UTF_8));
        String reference = "DOC-" + referenceSeed.toString().substring(0, 8).toUpperCase();

        var existingKey = idempotencyKeyService.find(idempotencyKey.trim());
        if (existingKey.isPresent()) {
            idempotencyKeyService.verify(existingKey.get(), IDEMPOTENCY_SCOPE, requestHash);
            return crud.get("school-documents", UUID.fromString(existingKey.get().getResultRef()));
        }
        SchoolDocument prior = em.createQuery(
                        "select d from SchoolDocument d where d.reference = :reference",
                        SchoolDocument.class)
                .setParameter("reference", reference)
                .getResultStream()
                .findFirst()
                .orElse(null);
        if (prior != null) {
            throw Errors.conflict("DUPLICATE_UPLOAD", "This document was already uploaded");
        }

        String relativePath = null;
        try {
            relativePath = storage.store(user.tenantId(), referenceSeed, file);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("reference", reference);
            body.put("title", title.trim());
            body.put("category", category == null || category.isBlank() ? "GENERAL" : category.trim());
            body.put("description", description);
            body.put("fileName", file.getOriginalFilename());
            body.put("filePath", relativePath);
            body.put("mimeType", file.getContentType());
            body.put("fileSize", file.getSize());
            body.put("documentDate",
                    documentDate == null || documentDate.isBlank()
                            ? LocalDate.now().toString() : documentDate.trim());
            body.put("uploadedById", user.id());
            body.put("status", "ACTIVE");
            Map<String, Object> created = crud.create("school-documents", body);
            Object createdId = created.get("id");
            if (createdId == null || createdId.toString().isBlank()) {
                throw Errors.badRequest("UPLOAD_FAILED", "The document id could not be read");
            }
            idempotencyKeys.save(idempotencyKeyService.newKey(
                    idempotencyKey.trim(), IDEMPOTENCY_SCOPE, requestHash, createdId.toString()));
            return created;
        } catch (IOException ex) {
            storage.delete(relativePath);
            throw Errors.badRequest("UPLOAD_FAILED", "The document could not be stored");
        } catch (RuntimeException ex) {
            // Do not leave an orphaned file if metadata creation fails.
            storage.delete(relativePath);
            throw ex;
        }
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> download(@PathVariable UUID id) {
        policy.require("school-documents", ResourceAccessPolicy.Action.READ);
        Map<String, Object> document = crud.get("school-documents", id);
        String fileName = String.valueOf(document.getOrDefault("fileName", "document"));
        String mimeType = String.valueOf(document.getOrDefault("mimeType", MediaType.APPLICATION_OCTET_STREAM_VALUE));
        Resource resource = new FileSystemResource(storage.resolve(String.valueOf(document.get("filePath"))));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        mimeType.isBlank() ? MediaType.APPLICATION_OCTET_STREAM_VALUE : mimeType))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName.replace('"', '_') + "\"")
                .body(resource);
    }

    private String fingerprint(
            String key, UUID tenantId, MultipartFile file, String title,
            String category, String description, String documentDate) {
        try {
            return PocketMoneyHashes.rawSha256(
                    key.trim() + "|" + tenantId + "|" + file.getOriginalFilename()
                            + "|" + file.getSize() + "|" + PocketMoneyHashes.rawSha256(file.getBytes())
                            + "|" + title.trim() + "|" + category + "|" + description
                            + "|" + documentDate);
        } catch (IOException exception) {
            throw Errors.badRequest("UPLOAD_FAILED", "The document could not be read");
        }
    }
}
