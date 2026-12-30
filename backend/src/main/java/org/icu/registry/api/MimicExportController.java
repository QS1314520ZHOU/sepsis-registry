package org.icu.registry.api;

import org.icu.registry.etl.MimicExportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * MIMIC 导出：慢结果写入本地存储桶，点击优先从桶下载。
 * GET /preview  预览行数
 * GET /zip      下载 ZIP（桶内有则直接下，无则生成并写入）
 * GET /zip/status 桶状态
 * GET /{table}  单表 CSV
 */
@RestController
@RequestMapping("/api/export/mimic")
@CrossOrigin
public class MimicExportController {
    private static final Logger log = LoggerFactory.getLogger(MimicExportController.class);

    @Autowired private MimicExportService service;
    @Autowired private ExportStorageService storage;

    @GetMapping("/preview")
    public Map<String, Object> preview() {
        Map<String, String> tables = service.exportAll();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
        out.put("deidentified", false);
        out.put("idPolicy", "患者_id与来源记录_id保留原始MongoDB _id");
        out.put("format", "MIMIC-III风格（中文表头）");
        out.put("bucket", storage.status());
        Map<String, Integer> rows = new LinkedHashMap<>();
        Map<String, Integer> cols = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : tables.entrySet()) {
            String raw = e.getValue();
            if (raw.endsWith("\n")) raw = raw.substring(0, raw.length() - 1);
            String[] lines = raw.isEmpty() ? new String[0] : raw.split("\n", -1);
            int nonEmpty = 0;
            for (String line : lines) if (!line.isEmpty()) nonEmpty++;
            int dataRows = Math.max(0, nonEmpty - 1);
            if (e.getKey().equals("README.txt")) {
                rows.put(e.getKey(), nonEmpty);
                cols.put(e.getKey(), 0);
            } else {
                rows.put(e.getKey(), dataRows);
                cols.put(e.getKey(), lines.length > 0 ? csvColumnCount(lines[0]) : 0);
            }
        }
        out.put("tables", rows);
        out.put("columns", cols);
        return out;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> out = storage.status();
        out.put("zipBuilding", storage.isZipBuilding());
        out.put("zipFresh", storage.existsFresh(ExportStorageService.KEY_MIMIC_ZIP));
        return out;
    }

    @GetMapping("/{table}")
    public ResponseEntity<byte[]> table(@PathVariable String table) throws IOException {
        String name = table;
        if (name.equalsIgnoreCase("README") || name.equalsIgnoreCase("README.txt")) {
            name = "README.txt";
        } else {
            // exportAll 的键均为小写 *.csv；Windows 桶大小写不敏感会掩盖问题，Linux 必须对齐
            if (!name.contains(".")) name = name + ".csv";
            name = name.toLowerCase(Locale.ROOT);
            if (name.equals("readme.txt")) name = "README.txt";
        }
        // README 等非 CSV 也在 exportAll 内
        if (name.equals("README.txt")) {
            String key = "table_README.txt";
            if (storage.existsFresh(key)) {
                return ResponseEntity.ok()
                        .header("Content-Disposition", "attachment; filename=\"README.txt\"")
                        .contentType(MediaType.TEXT_PLAIN)
                        .body(Files.readAllBytes(storage.fileFor(key)));
            }
            Map<String, String> tables = service.exportAll();
            String txt = tables.get("README.txt");
            if (txt == null) return ResponseEntity.notFound().build();
            storage.write(key, txt.getBytes(StandardCharsets.UTF_8));
            return ResponseEntity.ok()
                    .header("Content-Disposition", "attachment; filename=\"README.txt\"")
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(Files.readAllBytes(storage.fileFor(key)));
        }
        // labitems from bucket or generate
        if (name.equals("labitems.csv")) {
            if (storage.existsFresh(ExportStorageService.KEY_LABITEMS)) {
                return storage.csvDownloadResponse(ExportStorageService.KEY_LABITEMS, "labitems.csv");
            }
            String csv = service.labitemsCsv();
            storage.write(ExportStorageService.KEY_LABITEMS, withBom(csv));
            return storage.csvDownloadResponse(ExportStorageService.KEY_LABITEMS, "labitems.csv");
        }
        String key = "table_" + name;
        // 桶内新鲜单表直接下，避免每次点开都全量 exportAll
        if (storage.existsFresh(key)) {
            return storage.csvDownloadResponse(key, name);
        }
        Map<String, String> tables = service.exportAll();
        String csv = tables.get(name);
        if (csv == null) return ResponseEntity.notFound().build();
        storage.write(key, withBom(csv));
        return storage.csvDownloadResponse(key, name);
    }

    private static byte[] withBom(String text) {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        if (body.length >= 3
                && (body[0] & 0xFF) == 0xEF
                && (body[1] & 0xFF) == 0xBB
                && (body[2] & 0xFF) == 0xBF) {
            return body;
        }
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] bytes = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, bytes, 0, bom.length);
        System.arraycopy(body, 0, bytes, bom.length, body.length);
        return bytes;
    }

    /**
     * 下载 ZIP：桶内有新鲜文件直接下；否则同步生成并写入存储桶。
     * generate=true 强制重建。
     */
    @GetMapping("/zip")
    public ResponseEntity<byte[]> zip(@RequestParam(defaultValue = "false") boolean generate) throws IOException {
        if (!generate && storage.existsFresh(ExportStorageService.KEY_MIMIC_ZIP)) {
            log.info("mimic zip hit storage bucket");
            return storage.downloadResponse(ExportStorageService.KEY_MIMIC_ZIP, currentZipName());
        }
        // 生成中（含 force 重入）一律 503，避免并发双写
        if (storage.isZipBuilding()) {
            return ResponseEntity.status(503)
                    .header("Retry-After", "30")
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("ZIP 正在生成，请稍后重试".getBytes(StandardCharsets.UTF_8));
        }
        if (!storage.tryLockZip()) {
            return ResponseEntity.status(503)
                    .header("Retry-After", "30")
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("ZIP 正在生成，请稍后重试".getBytes(StandardCharsets.UTF_8));
        }
        try {
            byte[] bytes = buildZip();
            storage.write(ExportStorageService.KEY_MIMIC_ZIP, bytes);
            return storage.downloadResponse(ExportStorageService.KEY_MIMIC_ZIP, currentZipName());
        } finally {
            storage.unlockZip();
        }
    }

    /** 后台预热：桶内无新鲜 ZIP 则自动生成 */
    @Scheduled(initialDelay = 90_000, fixedDelay = 6L * 60 * 60 * 1000)
    public void prebuildZip() {
        try {
            if (storage.existsFresh(ExportStorageService.KEY_MIMIC_ZIP)) {
                log.info("mimic zip fresh in bucket, skip prebuild");
                return;
            }
            if (!storage.tryLockZip()) return;
            try {
                long t0 = System.currentTimeMillis();
                byte[] bytes = buildZip();
                storage.write(ExportStorageService.KEY_MIMIC_ZIP, bytes);
                log.info("mimic zip prebuilt in {} ms ({} bytes)", System.currentTimeMillis() - t0, bytes.length);
            } finally {
                storage.unlockZip();
            }
        } catch (Exception e) {
            log.warn("mimic zip prebuild failed: {}", e.getMessage());
        }
    }

    private byte[] buildZip() throws IOException {
        Map<String, String> tables = service.exportAll();
        tables.put("labitems.csv", service.labitemsCsv());
        ByteArrayOutputStream bos = new ByteArrayOutputStream(1 << 24);
        try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8)) {
            for (Map.Entry<String, String> e : tables.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF});
                zos.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private String currentZipName() {
        return "sepsis_mimic3_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm")) + ".zip";
    }

    private int csvColumnCount(String line) {
        int count = 1;
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') i++;
                else quoted = !quoted;
            } else if (c == ',' && !quoted) count++;
        }
        return count;
    }
}
