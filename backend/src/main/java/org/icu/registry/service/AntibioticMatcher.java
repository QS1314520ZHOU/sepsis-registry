package org.icu.registry.service;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 抗菌药物识别：字典（configDrug classification=抗生素）+ 关键词兜底 + 非抗菌黑名单。
 * 口径对齐 icu-sepsis-intelligence Icu05Rules 与 icu-quality-dashboard db.py。
 */
@Component
public class AntibioticMatcher {

    /** 特殊使用级关键词（quality-dashboard SPECIAL_GRADE_KEYWORDS） */
    private static final List<String> SPECIAL_GRADE = List.of(
            "亚胺培南", "美罗培南", "比阿培南", "帕尼培南", "厄他培南",
            "万古霉素", "去甲万古", "替考拉宁",
            "利奈唑胺", "替加环素",
            "多黏菌素", "多粘菌素",
            "两性霉素", "伏立康唑", "泊沙康唑", "卡泊芬净", "米卡芬净",
            "达托霉素", "头孢吡肟", "夫西地酸", "艾沙康唑", "依拉环素");

    /** 关键词兜底（Icu05Rules.ANTIBIOTIC_KEYWORDS，用全名/类后缀防化疗误中） */
    private static final List<String> KEYWORDS = List.of(
            "头孢", "培南", "青霉素", "西林", "沙星", "环素",
            "万古霉素", "去甲万古", "阿奇霉素", "红霉素", "克拉霉素", "罗红霉素",
            "甲硝唑", "奥硝唑", "替硝唑", "利奈唑胺", "替考拉宁", "磷霉素",
            "舒巴坦", "他唑巴坦", "阿维巴坦", "氨曲南",
            "达托霉素", "夫西地酸", "磺胺甲", "复方磺胺", "呋喃妥因", "呋喃唑酮", "吡哌酸",
            "氟康唑", "伏立康唑", "泊沙康唑", "艾沙康唑", "两性霉素",
            "卡泊芬净", "米卡芬净", "阿尼芬净", "多粘菌素", "多黏菌素", "黏菌素",
            "阿米卡星", "庆大霉素", "依替米星", "妥布霉素", "克林霉素", "林可霉素",
            "莫西沙星", "左氧氟沙星", "环丙沙星", "哌拉西林", "阿莫西林", "氨苄西林");

    /** 非抗菌黑名单（先于关键词判断） */
    private static final Set<String> NON_ANTIBIOTIC = Set.of(
            "肝素", "低分子", "华法林", "阿司匹林", "氯吡格雷",
            "维生素", "氯化钾", "胰岛素", "碳酸氢钠",
            "呋塞米", "甘露醇", "地塞米松", "甲泼尼龙",
            "丙泊酚", "咪达唑仑", "芬太尼", "右美托咪定", "吗啡",
            "布洛芬", "对乙酰氨基酚", "皮试",
            "多西他赛", "替加氟", "克拉屈滨", "米诺地尔",
            "柔红霉素", "多柔比星", "表柔比星", "博来霉素", "丝裂霉素",
            "滴眼液", "眼膏", "软膏");

    /**
     * @param name 药品名
     * @param dictionaryCodeSet configDrug 中 classification=抗生素 的 code 集合（可空）
     * @param code 当前药品 code
     */
    public boolean isAntibiotic(String name, String code, Set<String> dictionaryCodeSet) {
        if (name == null || name.isBlank()) return false;
        String n = name.trim();
        if (containsAny(n, NON_ANTIBIOTIC)) return false;
        if (code != null && dictionaryCodeSet != null && dictionaryCodeSet.contains(code)) return true;
        return containsAny(n, KEYWORDS);
    }

    public boolean isSpecialGrade(String name) {
        if (name == null) return false;
        return containsAny(name.trim(), SPECIAL_GRADE);
    }

    /** 命中方式：dictionary / keyword / null */
    public String matchMethod(String name, String code, Set<String> dictionaryCodeSet) {
        if (name == null) return null;
        String n = name.trim();
        if (containsAny(n, NON_ANTIBIOTIC)) return null;
        if (code != null && dictionaryCodeSet != null && dictionaryCodeSet.contains(code)) return "dictionary";
        if (containsAny(n, KEYWORDS)) return "keyword";
        return null;
    }

    private static boolean containsAny(String name, List<String> keys) {
        for (String k : keys) {
            if (name.contains(k)) return true;
        }
        return false;
    }

    private static boolean containsAny(String name, Set<String> keys) {
        for (String k : keys) {
            if (name.contains(k)) return true;
        }
        return false;
    }
}
