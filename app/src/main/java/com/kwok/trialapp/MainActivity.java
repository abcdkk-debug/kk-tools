package com.kwok.trialapp;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class MainActivity extends Activity {

    private static final int REQ_BLUETOOTH = 1001;

    // Hidden BluetoothDevice battery broadcast (no public constant).
    private static final String ACTION_BATTERY_LEVEL_CHANGED =
            "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    private static final String EXTRA_BATTERY_LEVEL =
            "android.bluetooth.device.extra.BATTERY_LEVEL";

    // BLE Battery Service / Battery Level characteristic.
    private static final UUID BATTERY_SERVICE =
            UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb");
    private static final UUID BATTERY_LEVEL_CHAR =
            UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb");

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private View homeLayout;
    private View bluetoothLayout;
    private View phoneBatteryLayout;
    private TextView phoneBatteryPercent;
    private TextView phoneBatteryStatus;
    private LinearLayout phoneBatteryRows;
    private BroadcastReceiver phoneBatteryReceiver;
    private TextView bluetoothStatus;
    private LinearLayout bluetoothList;
    private final Map<String, BluetoothDevice> knownDevices = new HashMap<>();
    private final Set<String> connectedAddresses = new HashSet<>();
    private final Map<String, Integer> batteryCache = new ConcurrentHashMap<>();
    private final Set<String> gattAttempted = new HashSet<>();
    // Addresses whose cached battery value came from a one-off BLE read.
    // Those values go stale, so a refresh drops them and re-reads instead
    // of showing the first reading forever.
    private final Set<String> bleBatteryAddresses = ConcurrentHashMap.newKeySet();
    // Bumped on every refresh so late profile-proxy callbacks from an
    // earlier refresh cannot re-add devices that have since disconnected.
    private int refreshGeneration = 0;
    private final List<BluetoothGatt> openGatts = new ArrayList<>();
    // One in-flight BLE battery read per device. A refresh (or returning
    // to the app) resets the attempt flags, and without this guard the
    // re-render would open a second GATT connection to a device whose
    // first read is still pending, which some devices answer with a
    // failed read (status 133) instead of a battery level.
    private final Set<String> gattInFlight = new HashSet<>();
    private final Map<BluetoothGatt, String> gattAddresses = new HashMap<>();
    // Devices seen disconnecting. Late battery broadcasts / GATT reads
    // for these are ignored, so a stale value cannot re-enter the cache
    // after disconnect cleared it and then be shown on reconnect.
    private final Set<String> disconnectedAddresses = ConcurrentHashMap.newKeySet();
    private BroadcastReceiver bluetoothReceiver;
    // Which screen is showing. Saved across recreation (rotation,
    // process death) so the user lands back on the same tool instead
    // of being bounced to the home list.
    private static final int SCREEN_HOME = 0;
    private static final int SCREEN_BLUETOOTH = 1;
    private static final int SCREEN_PHONE_BATTERY = 2;
    private static final String STATE_SCREEN = "currentScreen";
    private int currentScreen = SCREEN_HOME;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        homeLayout = findViewById(R.id.homeLayout);
        bluetoothLayout = findViewById(R.id.bluetoothLayout);
        phoneBatteryLayout = findViewById(R.id.phoneBatteryLayout);
        findViewById(R.id.bluetoothToolCard).setOnClickListener(v -> showBluetoothTool());
        findViewById(R.id.phoneBatteryToolCard).setOnClickListener(v -> showPhoneBatteryTool());
        findViewById(R.id.backButton).setOnClickListener(v -> showHome());
        findViewById(R.id.phoneBatteryBackButton).setOnClickListener(v -> showHome());

        phoneBatteryPercent = findViewById(R.id.phoneBatteryPercent);
        phoneBatteryStatus = findViewById(R.id.phoneBatteryStatus);
        phoneBatteryRows = findViewById(R.id.phoneBatteryRows);
        findViewById(R.id.phoneBatteryRefreshButton)
                .setOnClickListener(v -> refreshPhoneBattery());

        bluetoothStatus = findViewById(R.id.bluetoothStatus);
        bluetoothList = findViewById(R.id.bluetoothList);
        Button bluetoothRefreshButton = findViewById(R.id.bluetoothRefreshButton);
        bluetoothRefreshButton.setOnClickListener(v -> {
            resetBleBatteryAttempts();
            refreshBluetooth(true);
        });

        registerBluetoothReceiver();
        registerPhoneBatteryReceiver();

        // Restore the screen the user was on before recreation.
        if (savedInstanceState != null) {
            int restored = savedInstanceState.getInt(STATE_SCREEN, SCREEN_HOME);
            if (restored == SCREEN_BLUETOOTH) {
                showBluetoothTool();
            } else if (restored == SCREEN_PHONE_BATTERY) {
                showPhoneBatteryTool();
            } else {
                showHome();
            }
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_SCREEN, currentScreen);
    }

    private void showHome() {
        currentScreen = SCREEN_HOME;
        bluetoothLayout.setVisibility(View.GONE);
        phoneBatteryLayout.setVisibility(View.GONE);
        homeLayout.setVisibility(View.VISIBLE);
    }

    private void showBluetoothTool() {
        currentScreen = SCREEN_BLUETOOTH;
        homeLayout.setVisibility(View.GONE);
        phoneBatteryLayout.setVisibility(View.GONE);
        bluetoothLayout.setVisibility(View.VISIBLE);
        resetBleBatteryAttempts();
        refreshBluetooth(true);
    }

    private void showPhoneBatteryTool() {
        currentScreen = SCREEN_PHONE_BATTERY;
        homeLayout.setVisibility(View.GONE);
        bluetoothLayout.setVisibility(View.GONE);
        phoneBatteryLayout.setVisibility(View.VISIBLE);
        refreshPhoneBattery();
    }

    @Override
    public void onBackPressed() {
        if (bluetoothLayout.getVisibility() == View.VISIBLE
                || phoneBatteryLayout.getVisibility() == View.VISIBLE) {
            showHome();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (bluetoothLayout.getVisibility() == View.VISIBLE
                && hasBluetoothPermission()) {
            // Returning to the app: allow one fresh BLE battery attempt
            // per device instead of keeping an earlier failure forever.
            resetBleBatteryAttempts();
            refreshBluetooth(false);
        }
        if (phoneBatteryLayout.getVisibility() == View.VISIBLE) {
            refreshPhoneBattery();
        }
    }

    @Override
    protected void onDestroy() {
        if (bluetoothReceiver != null) {
            try {
                unregisterReceiver(bluetoothReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
        for (BluetoothGatt gatt : openGatts) {
            try {
                gatt.close();
            } catch (Exception ignored) {
            }
        }
        openGatts.clear();
        gattInFlight.clear();
        gattAddresses.clear();
        if (phoneBatteryReceiver != null) {
            try {
                unregisterReceiver(phoneBatteryReceiver);
            } catch (IllegalArgumentException ignored) {
            }
        }
        super.onDestroy();
    }


    // ---------- Phone battery ----------

    private void registerPhoneBatteryReceiver() {
        phoneBatteryReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (phoneBatteryLayout.getVisibility() == View.VISIBLE) {
                    renderPhoneBattery(intent);
                }
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(phoneBatteryReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(phoneBatteryReceiver, filter);
        }
    }

    private void refreshPhoneBattery() {
        Intent sticky = registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        renderPhoneBattery(sticky);
    }

    private void renderPhoneBattery(Intent intent) {
        if (intent == null) {
            phoneBatteryPercent.setText("--%");
            phoneBatteryStatus.setText("讀唔到電池資料");
            phoneBatteryRows.removeAllViews();
            return;
        }

        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        int percent = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
        phoneBatteryPercent.setText(percent >= 0 ? percent + "%" : "--%");

        int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        phoneBatteryStatus.setText(batteryStatusText(status, plugged));

        BatteryManager manager = getSystemService(BatteryManager.class);

        phoneBatteryRows.removeAllViews();
        addBatteryRow("健康度", batteryHealthText(
                intent.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)));
        int temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        addBatteryRow("溫度", temperature != Integer.MIN_VALUE
                ? String.format(Locale.getDefault(), "%.1f°C", temperature / 10f) : "未知");
        int voltage = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
        addBatteryRow("電壓", voltage > 0
                ? String.format(Locale.getDefault(), "%.3f V", voltage / 1000f) : "未知");
        addBatteryRow("電池類型", valueOrUnknown(
                intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)));

        if (manager != null) {
            int currentNow = manager.getIntProperty(
                    BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            if (currentNow != Integer.MIN_VALUE && currentNow != 0) {
                addBatteryRow("即時電流", String.format(Locale.getDefault(),
                        "%.0f mA", Math.abs(currentNow) / 1000f));
            }
            int chargeCounter = manager.getIntProperty(
                    BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
            if (chargeCounter != Integer.MIN_VALUE && chargeCounter > 0) {
                addBatteryRow("剩餘電量", String.format(Locale.getDefault(),
                        "%.0f mAh", chargeCounter / 1000f));
            }
            if (Build.VERSION.SDK_INT >= 28) {
                long remainingMs = manager.computeChargeTimeRemaining();
                if (remainingMs > 0) {
                    addBatteryRow("預計充滿需時", formatDuration(remainingMs));
                }
            }
        }
    }

    private void addBatteryRow(String label, String value) {
        TextView row = new TextView(this);
        row.setText(label + "：" + value);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        row.setTextColor(getColor(R.color.md_on_surface));
        row.setBackgroundResource(R.drawable.bg_device);
        int pad = dp(14);
        row.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        row.setLayoutParams(params);
        phoneBatteryRows.addView(row);
    }

    private String batteryStatusText(int status, int plugged) {
        String base;
        switch (status) {
            case BatteryManager.BATTERY_STATUS_CHARGING:
                base = "充電中";
                break;
            case BatteryManager.BATTERY_STATUS_FULL:
                base = "已充滿";
                break;
            case BatteryManager.BATTERY_STATUS_DISCHARGING:
                base = "使用中（放電）";
                break;
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING:
                base = "未充電";
                break;
            default:
                base = "狀態未知";
                break;
        }
        switch (plugged) {
            case BatteryManager.BATTERY_PLUGGED_AC:
                return base + " ・ AC 充電";
            case BatteryManager.BATTERY_PLUGGED_USB:
                return base + " ・ USB 充電";
            case BatteryManager.BATTERY_PLUGGED_WIRELESS:
                return base + " ・ 無線充電";
            default:
                return base;
        }
    }

    private String batteryHealthText(int health) {
        switch (health) {
            case BatteryManager.BATTERY_HEALTH_GOOD:
                return "良好";
            case BatteryManager.BATTERY_HEALTH_OVERHEAT:
                return "過熱";
            case BatteryManager.BATTERY_HEALTH_DEAD:
                return "已損壞";
            case BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE:
                return "電壓過高";
            case BatteryManager.BATTERY_HEALTH_COLD:
                return "過冷";
            case BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE:
                return "異常";
            default:
                return "未知";
        }
    }

    private String valueOrUnknown(String value) {
        return value != null && !value.trim().isEmpty() ? value : "未知";
    }

    private String formatDuration(long ms) {
        long totalMinutes = ms / 60000;
        long hours = totalMinutes / 60;
        long minutes = totalMinutes % 60;
        return hours > 0 ? hours + " 小時 " + minutes + " 分鐘" : minutes + " 分鐘";
    }

    // ---------- Bluetooth ----------

    private boolean hasBluetoothPermission() {
        if (Build.VERSION.SDK_INT < 31) {
            return true;
        }
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BLUETOOTH) {
            if (hasBluetoothPermission()) {
                refreshBluetooth(false);
            } else {
                bluetoothStatus.setText("未俾藍牙權限，列唔到設備。撳「重新整理」再俾權限。");
                bluetoothList.removeAllViews();
            }
        }
    }

    private void registerBluetoothReceiver() {
        bluetoothReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (ACTION_BATTERY_LEVEL_CHANGED.equals(action)) {
                    BluetoothDevice device =
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    int level = intent.getIntExtra(EXTRA_BATTERY_LEVEL, -1);
                    if (device != null && level >= 0 && level <= 100
                            && !disconnectedAddresses.contains(device.getAddress())) {
                        batteryCache.put(device.getAddress(), level);
                        renderBluetoothList();
                    }
                } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                        || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)
                        || BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                    if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                        // Reconnected: drop any earlier cached value so
                        // this connection re-reads instead of showing
                        // the previous session's battery level.
                        BluetoothDevice device =
                                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                        if (device != null) {
                            disconnectedAddresses.remove(device.getAddress());
                            gattAttempted.remove(device.getAddress());
                            batteryCache.remove(device.getAddress());
                            bleBatteryAddresses.remove(device.getAddress());
                        }
                    }
                    if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                        // Let a reconnected device retry its BLE battery
                        // read, and drop its cached value so the old
                        // reading is not shown after it reconnects.
                        BluetoothDevice device =
                                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                        if (device != null) {
                            disconnectedAddresses.add(device.getAddress());
                            gattAttempted.remove(device.getAddress());
                            batteryCache.remove(device.getAddress());
                            bleBatteryAddresses.remove(device.getAddress());
                        }
                    }
                    if (hasBluetoothPermission()) {
                        refreshBluetooth(false);
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_BATTERY_LEVEL_CHANGED);
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(bluetoothReceiver, filter);
        }
    }

    private void refreshBluetooth(boolean requestPermissionIfNeeded) {
        if (!hasBluetoothPermission()) {
            bluetoothStatus.setText("需要藍牙權限先列到連接住嘅設備。");
            bluetoothList.removeAllViews();
            if (requestPermissionIfNeeded && Build.VERSION.SDK_INT >= 31) {
                requestPermissions(
                        new String[]{Manifest.permission.BLUETOOTH_CONNECT},
                        REQ_BLUETOOTH);
            }
            return;
        }

        BluetoothManager manager = getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager != null ? manager.getAdapter() : null;
        if (adapter == null) {
            bluetoothStatus.setText("呢部機冇藍牙。");
            bluetoothList.removeAllViews();
            return;
        }
        if (!adapter.isEnabled()) {
            bluetoothStatus.setText("藍牙未開，開咗先再重新整理。");
            bluetoothList.removeAllViews();
            return;
        }

        knownDevices.clear();
        connectedAddresses.clear();
        final int generation = ++refreshGeneration;
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice device : bonded) {
                    knownDevices.put(device.getAddress(), device);
                    if (isConnectedByReflection(device)) {
                        connectedAddresses.add(device.getAddress());
                    }
                }
            }
        } catch (SecurityException e) {
            bluetoothStatus.setText("冇藍牙權限，列唔到設備。");
            return;
        }
        renderBluetoothList();

        // Profile proxies catch connected devices the reflection check misses
        // (and devices connected but not in the bonded list). Profile 4 is
        // HID_HOST (keyboards/mice; the constant is hidden in the SDK stub,
        // so use the literal). LE_AUDIO covers newer LE Audio earbuds
        // (API 33+; the constant is inlined, and getProfileProxy just
        // returns false for it on older Android).
        int[] profiles = {BluetoothProfile.HEADSET, BluetoothProfile.A2DP,
                BluetoothProfile.GATT, 4 /* HID_HOST */,
                BluetoothProfile.LE_AUDIO, BluetoothProfile.HEARING_AID};
        for (int profile : profiles) {
            adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int p, BluetoothProfile proxy) {
                    if (generation != refreshGeneration) {
                        // A newer refresh has superseded this one; ignore
                        // stale results instead of re-adding devices.
                        adapter.closeProfileProxy(p, proxy);
                        return;
                    }
                    try {
                        for (BluetoothDevice device : proxy.getConnectedDevices()) {
                            knownDevices.put(device.getAddress(), device);
                            connectedAddresses.add(device.getAddress());
                        }
                    } catch (SecurityException ignored) {
                    }
                    renderBluetoothList();
                    adapter.closeProfileProxy(p, proxy);
                }

                @Override
                public void onServiceDisconnected(int p) {
                }
            }, profile);
        }
    }

    private void renderBluetoothList() {
        if (bluetoothList == null) {
            return;
        }
        bluetoothList.removeAllViews();
        if (connectedAddresses.isEmpty()) {
            bluetoothStatus.setText("暫時冇連接住嘅藍牙設備。");
            return;
        }
        bluetoothStatus.setText("共 " + connectedAddresses.size() + " 部連接住：");

        List<BluetoothDevice> devices = new ArrayList<>();
        for (String address : connectedAddresses) {
            BluetoothDevice device = knownDevices.get(address);
            if (device != null) {
                devices.add(device);
            }
        }
        devices.sort((a, b) -> deviceName(a).compareToIgnoreCase(deviceName(b)));

        for (BluetoothDevice device : devices) {
            int battery = batteryLevel(device);
            String batteryText = battery >= 0 ? "電量 " + battery + "%" : "電量未知";
            if (battery < 0) {
                maybeReadBleBattery(device);
            }

            TextView row = new TextView(this);
            row.setText(deviceName(device) + "\n" + batteryText + " ・ " + device.getAddress());
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            row.setTextColor(getColor(R.color.md_on_surface));
            row.setTypeface(Typeface.DEFAULT);
            row.setLineSpacing(0, 1.3f);
            row.setBackgroundResource(R.drawable.bg_device);
            int pad = dp(14);
            row.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            params.topMargin = dp(8);
            row.setLayoutParams(params);
            bluetoothList.addView(row);
        }
    }

    private String deviceName(BluetoothDevice device) {
        try {
            String name = device.getName();
            if (name != null && !name.trim().isEmpty()) {
                return name;
            }
        } catch (SecurityException ignored) {
        }
        return "未命名設備";
    }

    /**
     * Battery from the hidden BluetoothDevice.getBatteryLevel(), read fresh
     * on every render so the value cannot go stale; the cache (filled by
     * the battery broadcast and BLE reads) is only a fallback for devices
     * where the hidden call is unavailable.
     */
    private int batteryLevel(BluetoothDevice device) {
        try {
            Method method = device.getClass().getMethod("getBatteryLevel");
            Object result = method.invoke(device);
            if (result instanceof Integer) {
                int level = (Integer) result;
                if (level >= 0 && level <= 100) {
                    batteryCache.put(device.getAddress(), level);
                    return level;
                }
            }
        } catch (Exception ignored) {
            // Not reported by this device / not accessible on this Android version.
        }
        Integer cached = batteryCache.get(device.getAddress());
        return cached != null ? cached : -1;
    }

    private boolean isConnectedByReflection(BluetoothDevice device) {
        try {
            Method method = device.getClass().getMethod("isConnected");
            Object result = method.invoke(device);
            return Boolean.TRUE.equals(result);
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Forget earlier BLE battery attempts and the values they produced, so
     * the next render re-reads them. Without this, a BLE-only device keeps
     * showing its first reading: batteryLevel() returns the cached value,
     * so maybeReadBleBattery() is never called again.
     */
    private void resetBleBatteryAttempts() {
        for (String address : bleBatteryAddresses) {
            batteryCache.remove(address);
        }
        bleBatteryAddresses.clear();
        gattAttempted.clear();
    }

    /** Fallback for BLE devices: read the standard Battery Service (0x180F/0x2A19). */
    private void maybeReadBleBattery(BluetoothDevice device) {
        int type = device.getType();
        if (type != BluetoothDevice.DEVICE_TYPE_LE
                && type != BluetoothDevice.DEVICE_TYPE_DUAL) {
            return;
        }
        if (gattInFlight.contains(device.getAddress())) {
            return;
        }
        if (!gattAttempted.add(device.getAddress())) {
            return;
        }
        gattInFlight.add(device.getAddress());
        try {
            BluetoothGatt gatt = device.connectGatt(this, false, new BluetoothGattCallback() {
                @Override
                public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        g.discoverServices();
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        closeGatt(g);
                    }
                }

                @Override
                public void onServicesDiscovered(BluetoothGatt g, int status) {
                    BluetoothGattService service = g.getService(BATTERY_SERVICE);
                    BluetoothGattCharacteristic characteristic =
                            service != null ? service.getCharacteristic(BATTERY_LEVEL_CHAR) : null;
                    if (characteristic == null || !g.readCharacteristic(characteristic)) {
                        closeGatt(g);
                    }
                }

                // Android 13+ (API 33) calls this signature; the old one
                // below is deprecated there and no longer invoked, so both
                // are overridden: new for API 33+, old for API 26–32.
                @Override
                public void onCharacteristicRead(BluetoothGatt g,
                                                 BluetoothGattCharacteristic characteristic,
                                                 byte[] value,
                                                 int status) {
                    if (status == BluetoothGatt.GATT_SUCCESS
                            && BATTERY_LEVEL_CHAR.equals(characteristic.getUuid())
                            && value != null && value.length > 0) {
                        int level = value[0] & 0xFF;
                        if (level <= 100
                                && !disconnectedAddresses.contains(device.getAddress())) {
                            batteryCache.put(device.getAddress(), level);
                            bleBatteryAddresses.add(device.getAddress());
                            mainHandler.post(() -> renderBluetoothList());
                        }
                    }
                    closeGatt(g);
                }

                @Override
                public void onCharacteristicRead(BluetoothGatt g,
                                                 BluetoothGattCharacteristic characteristic,
                                                 int status) {
                    if (status == BluetoothGatt.GATT_SUCCESS
                            && BATTERY_LEVEL_CHAR.equals(characteristic.getUuid())) {
                        Integer level = characteristic.getIntValue(
                                BluetoothGattCharacteristic.FORMAT_UINT8, 0);
                        if (level != null && level >= 0 && level <= 100
                                && !disconnectedAddresses.contains(device.getAddress())) {
                            batteryCache.put(device.getAddress(), level);
                            bleBatteryAddresses.add(device.getAddress());
                            mainHandler.post(() -> renderBluetoothList());
                        }
                    }
                    closeGatt(g);
                }
            }, BluetoothDevice.TRANSPORT_LE);
            if (gatt != null) {
                openGatts.add(gatt);
                gattAddresses.put(gatt, device.getAddress());
                // Don't leave a GATT connection hanging if the device never answers.
                mainHandler.postDelayed(() -> closeGatt(gatt), 10000);
            } else {
                gattInFlight.remove(device.getAddress());
            }
        } catch (SecurityException ignored) {
            gattInFlight.remove(device.getAddress());
        }
    }

    private void closeGatt(BluetoothGatt gatt) {
        mainHandler.post(() -> {
            String address = gattAddresses.remove(gatt);
            if (address != null) {
                gattInFlight.remove(address);
            }
            if (openGatts.remove(gatt)) {
                try {
                    gatt.disconnect();
                } catch (Exception ignored) {
                }
                try {
                    gatt.close();
                } catch (Exception ignored) {
                }
            }
        });
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
