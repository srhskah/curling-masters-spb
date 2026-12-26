package com.example.service;

import com.example.entity.DbTransferAudit;
import com.example.entity.User;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/**
 * 总控台一键导入/导出数据库。
 */
public interface DbTransferService {

    enum ExportMode {
        SCHEMA("仅表结构"),
        DATA("仅数据"),
        FULL("表结构+数据");

        private final String label;

        ExportMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static ExportMode from(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("导出模式不能为空");
            }
            return ExportMode.valueOf(raw.trim().toUpperCase());
        }
    }

    enum ImportMode {
        /** 不破坏表结构：仅新增（INSERT IGNORE）——超管与普管 */
        DATA_INSERT_ONLY("不破坏表结构·仅新增"),
        /** 不破坏表结构：覆盖导入（REPLACE）——仅超管 */
        DATA_OVERWRITE("不破坏表结构·覆盖导入"),
        /** 覆盖/新建表+导入数据——仅超管 */
        FULL_REPLACE("全库覆盖·新建表+数据");

        private final String label;

        ImportMode(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        public static ImportMode from(String raw) {
            if (raw == null || raw.isBlank()) {
                throw new IllegalArgumentException("导入模式不能为空");
            }
            return ImportMode.valueOf(raw.trim().toUpperCase());
        }

        public boolean requiresSuperAdmin() {
            return this == DATA_OVERWRITE || this == FULL_REPLACE;
        }
    }

    Map<String, Object> exportDatabase(ExportMode mode, User operator);

    Map<String, Object> importDatabase(ImportMode mode, MultipartFile file, String signature, User operator);

    List<DbTransferAudit> listRecentAudits(int limit);

    Resource resolveExportResource(String tempToken);
}
