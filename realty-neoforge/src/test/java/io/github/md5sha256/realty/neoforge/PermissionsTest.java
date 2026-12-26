package io.github.md5sha256.realty.neoforge;

import org.junit.jupiter.api.Test;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PermissionsTest {
    @Test
    void defaultsMatchPaperDescriptor() throws Exception {
        var descriptor = Path.of("../realty-paper/src/main/resources/paper-plugin.yml");
        var nodes = YamlConfigurationLoader.builder().path(descriptor).build().load().node("permissions");
        Set<String> publicNodes = new HashSet<>();
        for (var entry : nodes.childrenMap().entrySet()) {
            String name = entry.getKey().toString();
            String fallback = entry.getValue().node("default").getString("op");
            if ("true".equals(fallback)) {
                publicNodes.add(name);
            }
            assertEquals(!"false".equals(fallback), PermissionDefaults.allowed(name, null, true, true), name);
        }
        assertEquals(publicNodes, PermissionDefaults.DEFAULT_TRUE);
    }

    @Test
    void explicitDenyWinsEvenForOperatorsAndPublicCommands() {
        assertFalse(PermissionDefaults.allowed("realty.command.help", false, true, true));
        assertFalse(PermissionDefaults.allowed("realty.command.transfer.others", false, true, true));
        assertFalse(PermissionDefaults.allowed("realty.bypass.conflict-of-interest", null, false, true));
        assertTrue(PermissionDefaults.allowed("realty.bypass.conflict-of-interest", true, false, true));
    }
}
