package dev.jason.gboardpatches.extension.bluetoothmicrophone;
import org.junit.*;
import static org.junit.Assert.*;
public final class GboardBluetoothMicrophoneRuntimeTest {
    @Test public void readsExactFlagNameWithPerReceiverClassCaching() throws Throwable {
        assertEquals("enable_use_bluetooth_setting", GboardBluetoothMicrophoneRuntime.readFlagName(new FirstReceiver("enable_use_bluetooth_setting")));
        assertEquals("unrelated", GboardBluetoothMicrophoneRuntime.readFlagName(new SecondReceiver("unrelated")));
        assertNull(GboardBluetoothMicrophoneRuntime.readFlagName(new WrongTypeReceiver(Integer.valueOf(1))));
    }
    @Test public void seamForcesOnlyEnabledExactBooleanFalse() {
        TestSharedPreferences enabledPreferences = new TestSharedPreferences();
        enabledPreferences.values.put(GboardBluetoothMicrophoneSettings.PREF_KEY_ENABLED, Boolean.TRUE);
        TestSharedPreferences disabledPreferences = new TestSharedPreferences();
        disabledPreferences.values.put(GboardBluetoothMicrophoneSettings.PREF_KEY_ENABLED, Boolean.FALSE);
        TestSharedPreferences malformedPreferences = new TestSharedPreferences();
        malformedPreferences.values.put(GboardBluetoothMicrophoneSettings.PREF_KEY_ENABLED, Integer.valueOf(1));
        assertEquals(Boolean.TRUE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("enable_use_bluetooth_setting"), Boolean.FALSE, enabledPreferences));
        assertSame(Boolean.FALSE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("enable_use_bluetooth_setting"), Boolean.FALSE, disabledPreferences));
        assertSame(Boolean.FALSE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("enable_use_bluetooth_setting"), Boolean.FALSE, malformedPreferences));
        assertSame(Boolean.FALSE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("unrelated"), Boolean.FALSE, enabledPreferences));
        assertSame(Boolean.FALSE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new WrongTypeReceiver(Integer.valueOf(1)), Boolean.FALSE, enabledPreferences));
        assertNull(GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(null, null, enabledPreferences));
    }
    @Test public void irrelevantResultsDoNotReadPreferencesOnTheFlagGetterHotPath() {
        TestSharedPreferences preferences = new TestSharedPreferences();
        assertSame(Boolean.FALSE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("unrelated"), Boolean.FALSE, preferences));
        assertSame(Boolean.TRUE, GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("enable_use_bluetooth_setting"), Boolean.TRUE, preferences));
        assertEquals("false", GboardBluetoothMicrophoneRuntime.applyOverriddenFlagValue(new FirstReceiver("enable_use_bluetooth_setting"), "false", preferences));
        assertEquals(0, preferences.getAllCalls);
    }
    private static final class FirstReceiver {
        private final String a;
        private FirstReceiver(String flagName) { a = flagName; }
    }
    private static final class SecondReceiver {
        private final String a;
        private SecondReceiver(String flagName) { a = flagName; }
    }
    private static final class WrongTypeReceiver {
        private final Integer a;
        private WrongTypeReceiver(Integer value) { a = value; }
    }
}
