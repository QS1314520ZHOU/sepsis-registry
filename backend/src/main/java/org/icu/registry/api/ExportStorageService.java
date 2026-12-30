package org.icu.registry.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * 本地导出存储桶：慢结果（ZIP/CSV）落盘，点击时优先从磁盘下载。
 * 目录默认 ${user.dir}/storage/exports，可用 export.storage-dir 覆盖。
 */
@Service
public class ExportStorageService {
    private static final Logger log = LoggerFactory.getLogger(ExportStorageService.class);
    public static final String KEY_MIMIC_ZIP = "mimic3.zip";
    public static final String KEY_COVERAGE = "coverage.csv";
    public static final String KEY_TRAJECTORY = "trajectory_pilot.csv";
    public static final String KEY_PHENOTYPE = "phenotype_summary.csv";
    public static final String KEY_LABITEMS = "labitems.csv";

    /** 存储桶内文件有效期内可直接下载；过期则下载时重新生成 */
    public static final long TTL_MS = 6L * 60 * 60 * 1000; // 6h

    private final Path bucket;
    private final Map<String, Instant> writtenAt = new ConcurrentHashMap<>();
    private final AtomicBoolean zipBuilding = new AtomicBoolean(false);

    public ExportStorageService(@Value("${export.storage-dir:}") String configured) {
        String dir = configured == null || configured.isBlank()
                ? System.getProperty("user.dir") + java.io.File.separator + "storage" + java.io.File.separator + "exports"
                : configured;
        this.bucket = Paths.get(dir);
        try {
            Files.createDirectories(bucket);
            log.info("export storage bucket: {}", bucket.toAbsolutePath());
        } catch (IOException e) {
            throw new IllegalStateException("无法创建导出存储目录: " + bucket, e);
        }
    }

    public Path bucketPath() { return bucket; }

    public Path fileFor(String key) {
        // prevent path traversal
        String safe = key.replaceAll("[^a-zA-Z0-9._-]", "_");
        return bucket.resolve(safe);
    }

    public boolean existsFresh(String key) {
        synchronized (this) {
            Path p = fileFor(key);
            if (!Files.exists(p)) return false;
            Instant t = writtenAt.get(key);
            if (t == null) {
                try { t = Files.getLastModifiedTime(p).toInstant(); }
                catch (IOException e) { return false; }
            }
            return t != null && Instant.now().isBefore(t.plusMillis(TTL_MS));
        }
    }

    public synchronized void write(String key, byte[] bytes) throws IOException {
        Path p = fileFor(key);
        // 每次独立 tmp，避免并发写同一 .tmp 互相踩踏
        Path tmp = bucket.resolve(fileFor(key).getFileName() + "." + UUID.randomUUID() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFail) {
            // Windows：目标被读占用或 ATOMIC_MOVE+REPLACE 不支持时，退化为普通替换
            try {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException replaceFail) {
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
                replaceFail.addSuppressed(atomicFail);
                throw replaceFail;
            }
        }
        writtenAt.put(key, Instant.now());
        log.info("stored export {} ({} bytes) -> {}", key, bytes.length, p.toAbsolutePath());
    }

    public synchronized void write(String key, String text) throws IOException {
        write(key, text.getBytes(StandardCharsets.UTF_8));
    }

    /** 使桶内文件立即过期（源数据重算后调用，避免下载到旧 CSV） */
    public synchronized void invalidate(String key) {
        writtenAt.remove(key);
        try {
            Files.deleteIfExists(fileFor(key));
            log.info("invalidated export {}", key);
        } catch (IOException e) {
            log.warn("invalidate {} failed: {}", key, e.getMessage());
        }
    }

    /** 按前缀批量失效（如 table_* 单表快照） */
    public synchronized void invalidatePrefixed(String prefix) {
        List<String> keys = new ArrayList<>(writtenAt.keySet());
        for (String k : keys) {
            if (k.startsWith(prefix)) invalidate(k);
        }
        try (Stream<Path> s = Files.list(bucket)) {
            s.filter(Files::isRegularFile)
             .filter(p -> p.getFileName().toString().startsWith(prefix)
                     && !p.getFileName().toString().endsWith(".tmp"))
             .forEach(p -> {
                 try {
                     Files.deleteIfExists(p);
                     log.info("invalidated export {}", p.getFileName());
                 } catch (IOException e) {
                     log.warn("invalidate {} failed: {}", p.getFileName(), e.getMessage());
                 }
             });
        } catch (IOException e) {
            log.warn("list for invalidatePrefixed: {}", e.getMessage());
        }
    }

    /** 若存在则返回文件；否则 null */
    public Path existing(String key) {
        Path p = fileFor(key);
        return Files.exists(p) ? p : null;
    }

    public Optional<byte[]> readIfFresh(String key) {
        if (!existsFresh(key)) return Optional.empty();
        try {
            return Optional.of(Files.readAllBytes(fileFor(key)));
        } catch (IOException e) {
            log.warn("read {} failed: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bucket", bucket.toAbsolutePath().toString());
        List<Map<String, Object>> files = new ArrayList<>();
        try (Stream<Path> s = Files.list(bucket)) {
            s.filter(Files::isRegularFile)
             .filter(p -> !p.getFileName().toString().endsWith(".tmp"))
             .sorted(Comparator.comparing((Path p) -> p.getFileName().toString())).forEach(p -> {
                try {
                    Map<String, Object> f = new LinkedHashMap<>();
                    String name = p.getFileName().toString();
                    f.put("name", name);
                    f.put("bytes", Files.size(p));
                    f.put("modifiedAt", Files.getLastModifiedTime(p).toInstant().toString());
                    Instant t = writtenAt.get(name);
                    boolean fresh;
                    if (t != null) {
                        fresh = Instant.now().isBefore(t.plusMillis(TTL_MS));
                    } else {
                        fresh = Files.getLastModifiedTime(p).toInstant().plusMillis(TTL_MS).isAfter(Instant.now());
                    }
                    f.put("fresh", fresh);
                    files.add(f);
                } catch (IOException ignored) { }
            });
        } catch (IOException e) {
            log.warn("list bucket: {}", e.getMessage());
        }
        out.put("files", files);
        out.put("ttlHours", TTL_MS / 3600000);
        return out;
    }

    public ResponseEntity<byte[]> downloadResponse(String key, String downloadName) throws IOException {
        // 与 write 同锁：Windows 上读文件时并发 move 会失败
        synchronized (this) {
            Path p = fileFor(key);
            if (!Files.exists(p)) {
                return ResponseEntity.notFound().build();
            }
            byte[] bytes = Files.readAllBytes(p);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + downloadName + "\"")
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(bytes.length)
                    .body(bytes);
        }
    }

    public ResponseEntity<byte[]> csvDownloadResponse(String key, String downloadName) throws IOException {
        synchronized (this) {
            Path p = fileFor(key);
            if (!Files.exists(p)) {
                return ResponseEntity.notFound().build();
            }
            byte[] bytes = Files.readAllBytes(p);
            bytes = ensureUtf8Bom(bytes);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + downloadName + "\"")
                    .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                    .contentLength(bytes.length)
                    .body(bytes);
        }
    }

    static byte[] ensureUtf8Bom(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return bytes;
        }
        byte[] out = new byte[bytes.length + 3];
        out[0] = (byte) 0xEF;
        out[1] = (byte) 0xBB;
        out[2] = (byte) 0xBF;
        System.arraycopy(bytes, 0, out, 3, bytes.length);
        return out;
    }

    public boolean tryLockZip() { return zipBuilding.compareAndSet(false, true); }
    public void unlockZip() { zipBuilding.set(false); }
    public boolean isZipBuilding() { return zipBuilding.get(); }

    public String stamp() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
    }
}
