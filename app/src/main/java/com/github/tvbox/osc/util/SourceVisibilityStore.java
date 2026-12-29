package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.SourceBean;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** 独立于配置、历史、收藏的持久规则。显式 JSON 字段避免 release 混淆破坏存档。 */
public final class SourceVisibilityStore {
    public interface Storage {
        String read();
        boolean write(String json);
    }

    public static final String NAME_REASON = "站点名称命中 18+ 关键词";
    public static final String CATEGORY_REASON = "成人类目数量和占比达到整站识别规则";

    public static final class Rule {
        public final String id, name, reason;
        public final boolean manual, allowed;

        Rule(String id, String name, String reason, boolean manual, boolean allowed) {
            this.id = id;
            this.name = name;
            this.reason = reason;
            this.manual = manual;
            this.allowed = allowed;
        }
    }

    private final Storage storage;
    private final LinkedHashMap<String, Rule> rules = new LinkedHashMap<>();

    public SourceVisibilityStore(Storage storage) {
        this.storage = storage;
        String json = storage.read();
        if (json == null || json.isEmpty()) return;
        for (JsonElement element : JsonParser.parseString(json).getAsJsonArray()) {
            JsonObject row = element.getAsJsonObject();
            Rule rule = new Rule(row.get("id").getAsString(), row.get("name").getAsString(),
                    row.get("reason").getAsString(), row.get("manual").getAsBoolean(), row.get("allowed").getAsBoolean());
            rules.put(rule.id, rule);
        }
    }

    public synchronized List<Rule> rules() { return new ArrayList<>(rules.values()); }
    public synchronized Rule rule(SourceBean source) { return source == null ? null : rules.get(SourceIdentity.of(source)); }

    public synchronized boolean isVisible(SourceBean source, boolean filterAdult) {
        if (source == null || source.getKey().isEmpty()) return false;
        Rule rule = rule(source);
        if (rule != null && rule.manual) return false;
        if (!filterAdult || (rule != null && rule.allowed)) return true;
        return !(rule != null && !rule.reason.isEmpty()) && !AdultFilter.isAdultSourceName(source.getName());
    }

    public synchronized List<SourceBean> visible(List<SourceBean> sources, boolean filterAdult) {
        List<SourceBean> out = new ArrayList<>();
        if (sources != null) for (SourceBean source : sources) if (isVisible(source, filterAdult)) out.add(source);
        return out;
    }

    /** 刷新、重新合并只更新快照；已不在当前配置的规则也保留。 */
    public synchronized void observe(List<SourceBean> sources) {
        LinkedHashMap<String, Rule> next = new LinkedHashMap<>(rules);
        for (SourceBean source : sources) {
            String id = SourceIdentity.of(source);
            Rule old = next.get(id);
            boolean named = AdultFilter.isAdultSourceName(source.getName());
            if (old != null || named) {
                next.put(id, new Rule(id, source.getName(), named ? NAME_REASON : old.reason,
                        old != null && old.manual, old != null && old.allowed));
            }
        }
        save(next);
    }

    public synchronized void hide(SourceBean source) {
        Rule old = rule(source);
        replace(new Rule(SourceIdentity.of(source), source.getName(), old == null ? "" : old.reason,
                true, old != null && old.allowed));
    }

    public synchronized void setManual(String id, boolean hidden) {
        Rule old = rules.get(id);
        if (old != null) replace(new Rule(id, old.name, old.reason, hidden, old.allowed));
    }

    public synchronized void setAllowed(String id, boolean allowed) {
        Rule old = rules.get(id);
        if (old != null) replace(new Rule(id, old.name, old.reason, old.manual, allowed));
    }

    public synchronized void rememberAutomatic(SourceBean source, String reason) {
        Rule old = rule(source);
        if (old == null && reason.isEmpty()) return;
        replace(new Rule(SourceIdentity.of(source), source.getName(), reason,
                old != null && old.manual, old != null && old.allowed));
    }

    private void replace(Rule rule) {
        LinkedHashMap<String, Rule> next = new LinkedHashMap<>(rules);
        if (!rule.manual && !rule.allowed && rule.reason.isEmpty()) next.remove(rule.id);
        else next.put(rule.id, rule);
        save(next);
    }

    private void save(LinkedHashMap<String, Rule> next) {
        String json = serialize(next);
        if (json.equals(serialize(rules))) return;
        if (!storage.write(json)) throw new IllegalStateException("隐藏名单保存失败，请重试");
        rules.clear();
        rules.putAll(next);
    }

    private static String serialize(LinkedHashMap<String, Rule> rules) {
        JsonArray array = new JsonArray();
        for (Rule rule : rules.values()) {
            JsonObject row = new JsonObject();
            row.addProperty("id", rule.id);
            row.addProperty("name", rule.name);
            row.addProperty("reason", rule.reason);
            row.addProperty("manual", rule.manual);
            row.addProperty("allowed", rule.allowed);
            array.add(row);
        }
        return array.toString();
    }
}
