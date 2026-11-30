package net.runelite.client.plugins.microbot.banksbankstander;

import net.runelite.client.plugins.microbot.util.inventory.Rs2Inventory;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class BanksBankStanderScriptTest {

    @Test
    void hasItemsReturnsTrueWhenAllConfiguredItemsPresent() throws Exception {
        BanksBankStanderScript script = new BanksBankStanderScript();
        BanksBankStanderConfig config = mock(BanksBankStanderConfig.class);

        when(config.firstItemIdentifier()).thenReturn("Knife");
        when(config.firstItemQuantity()).thenReturn(1);
        when(config.secondItemIdentifier()).thenReturn("Logs");
        when(config.secondItemQuantity()).thenReturn(27);
        when(config.thirdItemQuantity()).thenReturn(0);
        when(config.fourthItemQuantity()).thenReturn(0);

        setField(script, "config", config);
        setStaticField(BanksBankStanderScript.class, "firstItemId", 946);
        setStaticField(BanksBankStanderScript.class, "secondItemId", 1511);

        try (MockedStatic<Rs2Inventory> inventory = mockStatic(Rs2Inventory.class)) {
            inventory.when(() -> Rs2Inventory.hasItem(946)).thenReturn(true);
            inventory.when(() -> Rs2Inventory.hasItem(1511)).thenReturn(true);

            assertTrue(script.hasItems());
        }
    }

    @Test
    void hasItemsReturnsFalseWhenAnyConfiguredItemMissing() throws Exception {
        BanksBankStanderScript script = new BanksBankStanderScript();
        BanksBankStanderConfig config = mock(BanksBankStanderConfig.class);

        when(config.firstItemIdentifier()).thenReturn("Knife");
        when(config.firstItemQuantity()).thenReturn(1);
        when(config.secondItemIdentifier()).thenReturn("Logs");
        when(config.secondItemQuantity()).thenReturn(27);
        when(config.thirdItemQuantity()).thenReturn(0);
        when(config.fourthItemQuantity()).thenReturn(0);

        setField(script, "config", config);
        setStaticField(BanksBankStanderScript.class, "firstItemId", 946);
        setStaticField(BanksBankStanderScript.class, "secondItemId", 1511);

        try (MockedStatic<Rs2Inventory> inventory = mockStatic(Rs2Inventory.class)) {
            // First item (knife) present, but second item (logs) ran out
            inventory.when(() -> Rs2Inventory.hasItem(946)).thenReturn(true);
            inventory.when(() -> Rs2Inventory.hasItem(1511)).thenReturn(false);

            assertFalse(script.hasItems());
        }

        try (MockedStatic<Rs2Inventory> inventory = mockStatic(Rs2Inventory.class)) {
            // First item (knife) missing, second item present
            inventory.when(() -> Rs2Inventory.hasItem(946)).thenReturn(false);
            inventory.when(() -> Rs2Inventory.hasItem(1511)).thenReturn(true);

            assertFalse(script.hasItems());
        }
    }

    @Test
    void hasConfiguredItemFallsBackToNameWhenIdNull() {
        BanksBankStanderScript script = new BanksBankStanderScript();

        try (MockedStatic<Rs2Inventory> inventory = mockStatic(Rs2Inventory.class)) {
            inventory.when(() -> Rs2Inventory.hasItem("Ranarr potion (unf)")).thenReturn(true);

            assertTrue(script.hasConfiguredItem(null, "Ranarr potion (unf)"));
            assertFalse(script.hasConfiguredItem(null, "Snape grass"));
            assertFalse(script.hasConfiguredItem(null, ""));
            assertFalse(script.hasConfiguredItem(null, null));
        }
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void setStaticField(Class<?> clazz, String fieldName, Object value) throws Exception {
        Field f = clazz.getDeclaredField(fieldName);
        f.setAccessible(true);
        f.set(null, value);
    }
}
