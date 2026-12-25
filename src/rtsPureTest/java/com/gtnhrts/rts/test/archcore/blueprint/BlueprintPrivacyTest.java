package com.gtnhrts.rts.test.archcore.blueprint;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.archcore.blueprint.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class BlueprintPrivacyTest {
    @Test void sanitizeRoutesGeometryConfigTypedFieldsAndDropsForbiddenAndUnknownWithSafeWarnings() {
        Map<String,String> raw = new LinkedHashMap<>();
        raw.put("Items", "{\"list\":[{\"string\":\"secret valued\"}]}");
        raw.put("Inventory.hotbar", "{\"list\":[]}");
        raw.put("Fluid", "{\"string\":\"secret fluid\"}");
        raw.put("Energy.tag", "{\"int\":42}");
        raw.put("network.nodes", "{\"int\":1}");
        raw.put("AE.cells", "{\"int\":1}");
        raw.put("player.name", "{\"string\":\"Alice\"}");
        raw.put("chat.last", "{\"string\":\"secret chat\"}");
        raw.put("pos", "{\"compound\":{}}");
        raw.put("world.dimension", "{\"int\":0}");
        raw.put("facing", "north");
        raw.put("connections", "north,east");
        raw.put("machineId", "gt:ebf");
        raw.put("signal", " { \"int\" : 7 } ");
        raw.put("unknownMystery", "{\"string\":\"secret payload\"}");
        PrivacyResult r = BlueprintPrivacy.sanitize("gt:ebf", raw);
        assertEquals(Map.of("facing","north","connections","north,east"), r.geometry()); assertEquals(r.geometry(), r.props());
        assertEquals(Map.of("machineId","gt:ebf"), r.config());
        assertEquals(Map.of("signal","{\"int\":7}"), r.beFields());
        assertTrue(r.issues().stream().allMatch(i -> i.severity()==Severity.WARNING && i.code().equals(BlueprintIssues.WARN_BE_FIELD_DROPPED)));
        assertTrue(r.issues().stream().anyMatch(i -> i.detail().contains("Items")));
        assertTrue(r.issues().stream().anyMatch(i -> i.detail().contains("unknownMystery")));
        assertTrue(r.issues().stream().noneMatch(i -> i.detail().contains("secret")));
        assertTrue(r.issues().stream().allMatch(i -> i.local().isEmpty()));
        assertThrows(UnsupportedOperationException.class, () -> r.geometry().put("x","y"));
        assertThrows(UnsupportedOperationException.class, () -> r.issues().add(BlueprintIssues.info("INFO",null,"x")));
        PrivacyResult empty = BlueprintPrivacy.sanitize("a", null);
        assertTrue(empty.geometry().isEmpty()); assertTrue(empty.config().isEmpty()); assertTrue(empty.beFields().isEmpty()); assertTrue(empty.issues().isEmpty());
    }

    @Test void forbiddenRootWinsOverAllowListAndExtensionsCannotOverrideIt() {
        BlueprintCaptureSpec std = BlueprintCaptureSpec.standard();
        Set<String> allowed = new LinkedHashSet<>(std.allowedBeFields()); allowed.add("Items"); allowed.add("Custom.safe"); allowed.add("network.foo");
        BlueprintCaptureSpec widening = new BlueprintCaptureSpec(std.limits(), allowed, std.forbiddenRoots(), std.singleBlockRule(), std.multiblockRule());
        Map<String,String> raw = new LinkedHashMap<>();
        raw.put("Items", "{\"string\":\"must drop\"}"); raw.put("network.foo", "{\"int\":1}"); raw.put("Custom.safe", "{\"bool\":true}"); raw.put("tier", "EV");
        PrivacyResult r = BlueprintPrivacy.sanitize("x", raw, widening);
        assertFalse(r.beFields().containsKey("Items")); assertFalse(r.beFields().containsKey("network.foo"));
        assertEquals("{\"bool\":true}", r.beFields().get("Custom.safe")); assertEquals("EV", r.config().get("tier"));
        assertTrue(r.issues().stream().anyMatch(i -> i.detail().equals("Items")));
        BlueprintCaptureSpec extended = std.withExtraAllowedBeFields(List.of("Items", "network.foo", "Custom.safe"));
        assertFalse(extended.allowedBeFields().contains("Items")); assertFalse(extended.allowedBeFields().contains("network.foo")); assertTrue(extended.allowedBeFields().contains("Custom.safe"));
        PrivacyResult ext = BlueprintPrivacy.sanitize("x", Map.of("Custom.safe","{\"int\":1}","Items","{\"int\":1}"), extended);
        assertTrue(ext.beFields().containsKey("Custom.safe")); assertFalse(ext.beFields().containsKey("Items"));
        assertTrue(std.forbiddenRoots().containsAll(BlueprintKeys.FORBIDDEN_ROOTS));
        assertTrue(BlueprintKeys.isForbidden("Fluid.anything")); assertFalse(BlueprintKeys.isForbidden("notFluid"));
    }

    @Test void invalidTypedValueIsDroppedAndAssertCleanReportsBlockerOnEveryMap() {
        PrivacyResult bad = BlueprintPrivacy.sanitize("x", Map.of("signal","{\"int\":1.5}","display","{\"double\":NaN}","activity","{\"unknown\":1}"));
        assertTrue(bad.beFields().isEmpty()); assertEquals(3,bad.issues().size());
        BlueprintCell cell = new BlueprintCell(new GridPos(0,0,0), "machine", 0,
                Map.of("facing","NORTH","Items.hidden","x"), Map.of("machineId","m","energy.stored","99"),
                Map.of("tier","{\"int\":1}","player.owner","{\"string\":\"secret\"}"), List.of());
        Blueprint b = BlueprintModelTest.base(1,1,1).cell(cell).build();
        List<BlueprintIssue> clean = BlueprintPrivacy.assertClean(b);
        assertTrue(clean.size() >= 3); assertTrue(clean.stream().allMatch(i -> i.severity()==Severity.BLOCKER)); assertTrue(clean.stream().allMatch(i -> i.code().equals("RTS-BLD-002")));
        assertTrue(clean.stream().noneMatch(i -> i.detail().contains("secret")));
        assertFalse(BlueprintModel.isValid(b)); assertTrue(BlueprintModel.blockingIssues(b).stream().anyMatch(i -> i.code().equals("RTS-BLD-002")));
        Blueprint safe = BlueprintModelTest.base(1,1,1).cell(new BlueprintCell(new GridPos(0,0,0),"machine",0,Map.of("facing","north"),Map.of("machineId","m"),Map.of("tier","{\"int\":1}"),List.of())).build();
        assertTrue(BlueprintPrivacy.assertClean(safe).isEmpty()); assertTrue(BlueprintModel.isValid(safe), safe.issues().toString());
    }
}
