package com.gtnhrts.external;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.gtnhrts.ai.AiToolSchema;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** S7：外部合成树/创造开关的工具契约已进入 OpenAI 工具 schema。 */
class ExternalToolSchemaTest {
    @Test
    void creativeAndTreeToolsAreDeclaredInSchema() {
        JsonArray tools = AiToolSchema.buildOpenAiToolsJson();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < tools.size(); i++) {
            JsonObject fn = tools.get(i).getAsJsonObject().getAsJsonObject("function");
            names.add(fn.get("name").getAsString());
        }
        String[] expected = {
                "autobuild_jobs_status",
                "autobuild_map_data", "autobuild_map_slice", "autobuild_map_trail_clear",
                "autobuild_area_add", "autobuild_area_remove",
                "autobuild_items", "autobuild_item_icon",
                "autobuild_row_plan",
                "autobuild_area_facing",
                "autobuild_rows_list",
                "autobuild_row_build",
                "autobuild_row_settings",
                "autobuild_rows_clear",
                "autobuild_rows_cables",
                "autobuild_placement_settings",
                "autobuild_creative_get", "autobuild_creative_set",
                "autobuild_tree_status", "autobuild_tree_select", "autobuild_tree_replan",
                "autobuild_tree_recipe_choices", "autobuild_tree_pick_recipe",
                "autobuild_tree_manual", "autobuild_tree_start",
                "autobuild_tree_recipe_disable", "autobuild_tree_recipe_restore",
                "autobuild_tree_pattern_draft", "autobuild_tree_pattern_save",
                "autobuild_patterns_list", "autobuild_pattern_delete",
                "autobuild_tree_queue_add", "autobuild_tree_queue_remove",
                "autobuild_tree_queue_count", "autobuild_tree_queue_clear"
        };
        for (String name : expected) {
            assertTrue(names.contains(name), "missing tool in schema: " + name);
        }
    }
}
