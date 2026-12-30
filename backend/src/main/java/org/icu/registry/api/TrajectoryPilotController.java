package org.icu.registry.api;

import org.icu.registry.etl.TrajectoryPilotService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/phenotypes/trajectory-pilot")
@CrossOrigin
public class TrajectoryPilotController {
    @Autowired private TrajectoryPilotService service;
    @Autowired private ExportStorageService storage;

    @GetMapping("/latest")
    public Map<String, Object> latest() { return service.latest(); }

    @GetMapping("/cache")
    public Map<String, Object> cache() { return service.cacheInfo(); }

    /** force=true 忽略缓存强制重算；默认缓存未过期直接返回 */
    @PostMapping("/run")
    public Map<String, Object> run(@RequestParam(defaultValue = "false") boolean force) {
        return service.run(force);
    }

    @GetMapping(value = "/export.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> exportCsv() throws IOException {
        String key = ExportStorageService.KEY_TRAJECTORY;
        if (storage.existsFresh(key)) {
            return storage.csvDownloadResponse(key, "trajectory_pilot.csv");
        }
        String csv = service.exportCsv();
        byte[] body = csv.getBytes(StandardCharsets.UTF_8);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] bytes = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, bytes, 0, bom.length);
        System.arraycopy(body, 0, bytes, bom.length, body.length);
        storage.write(key, bytes);
        // 直接回写入的字节，避免再读文件时与并发 write 竞态
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"trajectory_pilot.csv\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .contentLength(bytes.length)
                .body(bytes);
    }

    @GetMapping("/export-status")
    public Map<String, Object> exportStatus() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cache", service.cacheInfo());
        out.put("csvFresh", storage.existsFresh(ExportStorageService.KEY_TRAJECTORY));
        out.put("bucket", storage.status());
        return out;
    }
}
