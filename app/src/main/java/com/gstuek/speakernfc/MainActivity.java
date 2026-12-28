package com.gstuek.speakernfc;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.nfc.NdefMessage;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.MifareUltralight;
import android.nfc.tech.Ndef;
import android.nfc.tech.NfcA;
import android.nfc.tech.NfcF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * One screen:
 *  1. Tap the speaker's NFC mark: the app reads the tag and shows everything on it.
 *  2. If a Bluetooth address is on the tag, the app pairs with the speaker
 *     and asks Android to switch the sound to it.
 */
@SuppressLint("MissingPermission")
public class MainActivity extends Activity implements NfcAdapter.ReaderCallback {

    private static final int REQ_PERMISSION = 1;
    private static final int REQ_BT_ON = 2;
    private static final long AUDIO_WAIT_MS = 12000;

    private NfcAdapter nfc;
    private BluetoothAdapter bt;
    private BluetoothA2dp a2dp;
    private BluetoothDevice waitingForProxy;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statusView, nfcLine, btLine, speakerView, logView, detailsView;
    private Button connectBtn, btSettingsBtn, nfcSettingsBtn;
    private CheckBox autoBox;

    private String address;
    private String speakerName;
    private String lastDetails = "";
    private final StringBuilder log = new StringBuilder();
    private boolean receiverOn;
    private boolean audioDone;

    // ------------------------------------------------------------------
    // Screen

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("speaker", MODE_PRIVATE);
        nfc = NfcAdapter.getDefaultAdapter(this);
        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        bt = bm != null ? bm.getAdapter() : null;
        buildScreen();

        address = prefs.getString("address", null);
        speakerName = prefs.getString("name", null);
        showSpeaker();
        setStatus("Tap the phone on the speaker's NFC mark\nแตะโทรศัพท์ที่สัญลักษณ์ NFC ของลำโพง", 0);

        handleIntent(getIntent());
    }

    private void buildScreen() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        col.setPadding(pad, pad, pad, pad);
        scroll.addView(col);

        statusView = text(col, 18, true);
        statusView.setPadding(dp(14), dp(14), dp(14), dp(14));
        statusView.setGravity(Gravity.CENTER);

        nfcLine = text(col, 14, false);
        nfcSettingsBtn = button(col, "Turn on NFC · เปิด NFC",
                v -> startActivity(new Intent(Settings.ACTION_NFC_SETTINGS)));
        btLine = text(col, 14, false);

        TextView h1 = text(col, 13, true);
        h1.setText("SPEAKER · ลำโพง");
        h1.setPadding(0, dp(18), 0, dp(4));
        speakerView = text(col, 16, false);

        connectBtn = button(col, "Connect · เชื่อมต่อ", v -> startConnect());
        btSettingsBtn = button(col, "Open Bluetooth settings · เปิดตั้งค่าบลูทูธ",
                v -> startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)));

        autoBox = new CheckBox(this);
        autoBox.setText("Connect by itself after a tap · เชื่อมต่ออัตโนมัติเมื่อแตะ");
        autoBox.setChecked(prefs.getBoolean("auto", true));
        autoBox.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean("auto", on).apply());
        col.addView(autoBox);

        TextView h2 = text(col, 13, true);
        h2.setText("WHAT HAPPENED · สิ่งที่เกิดขึ้น");
        h2.setPadding(0, dp(18), 0, dp(4));
        logView = text(col, 13, false);

        TextView h3 = text(col, 13, true);
        h3.setText("ON THE TAG · ข้อมูลในแท็ก");
        h3.setPadding(0, dp(18), 0, dp(4));
        detailsView = text(col, 12, false);
        detailsView.setTypeface(Typeface.MONOSPACE);
        detailsView.setTextIsSelectable(true);
        detailsView.setText("Nothing read yet.");

        button(col, "Copy tag details · คัดลอก", v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("tag", lastDetails + "\n\n" + log));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        });

        TextView ver = text(col, 11, false);
        ver.setPadding(0, dp(16), 0, 0);
        try {
            ver.setText("Version " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (Exception ignored) { }

        setContentView(scroll);
    }

    private TextView text(LinearLayout parent, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(4), 0, dp(4));
        parent.addView(t);
        return t;
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        parent.addView(b);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** kind: 0 = neutral, 1 = good, 2 = problem */
    private void setStatus(String s, int kind) {
        statusView.setText(s);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(12));
        bg.setColor(kind == 1 ? Color.rgb(220, 245, 225) : kind == 2 ? Color.rgb(255, 232, 214)
                : Color.rgb(225, 236, 250));
        statusView.setBackground(bg);
    }

    private void addLog(String s) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
        log.append(time).append("  ").append(s).append('\n');
        logView.setText(log);
    }

    private void showSpeaker() {
        if (address == null) {
            speakerView.setText("Not found yet. Tap the speaker first.");
            connectBtn.setEnabled(false);
        } else {
            speakerView.setText((speakerName != null ? speakerName : "Bluetooth speaker") + "\n" + address);
            connectBtn.setEnabled(true);
        }
    }

    private void refreshLines() {
        if (nfc == null) {
            nfcLine.setText("NFC: this phone has no NFC");
            nfcSettingsBtn.setVisibility(View.GONE);
        } else if (!nfc.isEnabled()) {
            nfcLine.setText("NFC: off · ปิดอยู่");
            nfcSettingsBtn.setVisibility(View.VISIBLE);
        } else {
            nfcLine.setText("NFC: on · เปิดอยู่");
            nfcSettingsBtn.setVisibility(View.GONE);
        }
        if (bt == null) btLine.setText("Bluetooth: not available");
        else btLine.setText("Bluetooth: " + (bt.isEnabled() ? "on · เปิดอยู่" : "off · ปิดอยู่"));
    }

    // ------------------------------------------------------------------
    // NFC

    @Override
    protected void onResume() {
        super.onResume();
        refreshLines();
        if (nfc != null && nfc.isEnabled()) {
            Bundle opts = new Bundle();
            opts.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000);
            int flags = NfcAdapter.FLAG_READER_NFC_A | NfcAdapter.FLAG_READER_NFC_B
                    | NfcAdapter.FLAG_READER_NFC_F | NfcAdapter.FLAG_READER_NFC_V
                    | NfcAdapter.FLAG_READER_NFC_BARCODE;
            nfc.enableReaderMode(this, this, flags, opts);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (nfc != null) {
            try { nfc.disableReaderMode(this); } catch (Exception ignored) { }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @SuppressWarnings("deprecation")
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        Parcelable p = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG);
        if (p instanceof Tag) {
            Tag tag = (Tag) p;
            new Thread(() -> onTagDiscovered(tag)).start();
        }
    }

    /** Called by Android (on a background thread) when a tag touches the phone. */
    @Override
    public void onTagDiscovered(Tag tag) {
        StringBuilder r = new StringBuilder();
        r.append("Tag ID: ").append(TagParser.hex(tag.getId())).append('\n');
        r.append("Tag types:");
        for (String t : tag.getTechList()) r.append(' ').append(t.substring(t.lastIndexOf('.') + 1));
        r.append("\n\n");

        byte[] ndefBytes = null;
        Ndef ndef = Ndef.get(tag);
        if (ndef != null) {
            r.append("NDEF: ").append(ndef.getType()).append(", max ").append(ndef.getMaxSize())
                    .append(" bytes\n");
            NdefMessage m = ndef.getCachedNdefMessage();
            if (m == null) {
                try {
                    ndef.connect();
                    m = ndef.getNdefMessage();
                } catch (Exception e) {
                    r.append("Could not read NDEF: ").append(e).append('\n');
                } finally {
                    try { ndef.close(); } catch (Exception ignored) { }
                }
            }
            if (m != null) ndefBytes = m.toByteArray();
        } else {
            r.append("NDEF: none (the tag isn't in the standard format)\n");
        }

        TagParser.Result res = null;
        if (ndefBytes != null) {
            r.append("Message (").append(ndefBytes.length).append(" bytes): ")
                    .append(TagParser.hex(ndefBytes)).append("\n\n");
            res = TagParser.analyze(ndefBytes);
            r.append(res.report);
        }

        String raw = readRaw(tag);
        if (raw.length() > 0) r.append("\nRaw memory:\n").append(raw);

        final String details = r.toString();
        final TagParser.Result result = res;
        ui.post(() -> showRead(details, result));
    }

    /** Reads tag memory directly, for the types we know, so we can see non-standard layouts. */
    private String readRaw(Tag tag) {
        StringBuilder out = new StringBuilder();
        MifareUltralight mu = MifareUltralight.get(tag);
        NfcF nfcF = NfcF.get(tag);
        NfcA nfcA = NfcA.get(tag);
        try {
            if (mu != null) {
                mu.connect();
                for (int page = 0; page < 64; page += 4) {
                    byte[] b;
                    try { b = mu.readPages(page); } catch (Exception e) { break; }
                    out.append(String.format(Locale.ROOT, "p%02d: ", page)).append(TagParser.hex(b)).append('\n');
                }
            } else if (nfcF != null) {
                nfcF.connect();
                out.append("FeliCa system code ").append(TagParser.hex(nfcF.getSystemCode()))
                        .append(", PMm ").append(TagParser.hex(nfcF.getManufacturer())).append('\n');
                byte[] idm = tag.getId();
                for (int block = 0; block < 16; block += 4) {
                    byte[] data = felicaRead(nfcF, idm, block, 4);
                    if (data == null) break;
                    for (int k = 0; k < data.length / 16; k++) {
                        byte[] row = new byte[16];
                        System.arraycopy(data, k * 16, row, 0, 16);
                        out.append(String.format(Locale.ROOT, "b%02d: ", block + k))
                                .append(TagParser.hex(row)).append('\n');
                    }
                }
            } else if (nfcA != null) {
                nfcA.connect();
                for (int page = 0; page < 64; page += 4) {
                    byte[] b;
                    try { b = nfcA.transceive(new byte[]{0x30, (byte) page}); } catch (Exception e) { break; }
                    out.append(String.format(Locale.ROOT, "p%02d: ", page)).append(TagParser.hex(b)).append('\n');
                }
            }
        } catch (Exception e) {
            out.append("(raw read stopped: ").append(e.getClass().getSimpleName()).append(")\n");
        } finally {
            try { if (mu != null) mu.close(); } catch (Exception ignored) { }
            try { if (nfcF != null) nfcF.close(); } catch (Exception ignored) { }
            try { if (nfcA != null) nfcA.close(); } catch (Exception ignored) { }
        }
        return out.toString();
    }

    /** FeliCa "Read Without Encryption" of the NDEF service (0x000B). */
    private static byte[] felicaRead(NfcF f, byte[] idm, int firstBlock, int count) {
        try {
            int len = 1 + 1 + 8 + 1 + 2 + 1 + 2 * count;
            byte[] cmd = new byte[len];
            int i = 0;
            cmd[i++] = (byte) len;
            cmd[i++] = 0x06;
            System.arraycopy(idm, 0, cmd, i, 8); i += 8;
            cmd[i++] = 0x01;
            cmd[i++] = 0x0B; cmd[i++] = 0x00;
            cmd[i++] = (byte) count;
            for (int k = 0; k < count; k++) {
                cmd[i++] = (byte) 0x80;
                cmd[i++] = (byte) (firstBlock + k);
            }
            byte[] resp = f.transceive(cmd);
            if (resp == null || resp.length < 13 || resp[1] != 0x07 || resp[10] != 0) return null;
            int n = resp[12] & 0xFF;
            if (resp.length < 13 + 16 * n) return null;
            byte[] data = new byte[16 * n];
            System.arraycopy(resp, 13, data, 0, data.length);
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    private void showRead(String details, TagParser.Result res) {
        lastDetails = details;
        detailsView.setText(details);
        if (res != null && res.bt != null && TagParser.isValidAddress(res.bt.address)) {
            address = res.bt.address;
            speakerName = res.bt.name;
            prefs.edit().putString("address", address).putString("name", speakerName).apply();
            showSpeaker();
            addLog("Tag read. Speaker address " + address
                    + (speakerName != null ? " (" + speakerName + ")" : "") + ", from " + res.bt.source + ".");
            if (autoBox.isChecked()) {
                startConnect();
            } else {
                setStatus("Speaker found. Tap Connect.\nพบลำโพงแล้ว กด เชื่อมต่อ", 1);
            }
        } else {
            addLog("Tag read, but no Bluetooth address was found on it.");
            setStatus("Tag read, but no speaker address found.\nPlease send a screenshot of this screen.\n"
                    + "อ่านแท็กได้ แต่ไม่พบที่อยู่ลำโพง", 2);
        }
    }

    // ------------------------------------------------------------------
    // Bluetooth

    private void startConnect() {
        if (address == null) return;
        refreshLines();
        if (bt == null) {
            setStatus("This phone has no Bluetooth.", 2);
            return;
        }
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            addLog("Asking for the Nearby devices permission.");
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_PERMISSION);
            return;
        }
        if (!bt.isEnabled()) {
            addLog("Bluetooth is off. Asking to turn it on.");
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON);
            } catch (Exception e) {
                setStatus("Please turn on Bluetooth, then tap the speaker again.", 2);
            }
            return;
        }
        listen();
        audioDone = false;
        BluetoothDevice d;
        try {
            d = bt.getRemoteDevice(address);
        } catch (Exception e) {
            setStatus("The address on the tag isn't valid: " + address, 2);
            return;
        }
        int bond = d.getBondState();
        if (bond == BluetoothDevice.BOND_BONDED) {
            addLog("Already paired with this speaker. Switching sound to it.");
            setStatus("Connecting sound…\nกำลังเชื่อมต่อเสียง…", 0);
            connectAudio(d);
        } else if (bond == BluetoothDevice.BOND_BONDING) {
            addLog("Pairing is already in progress.");
            setStatus("Pairing… accept the pairing message if one shows.\nกำลังจับคู่…", 0);
        } else {
            boolean ok = d.createBond();
            addLog(ok ? "Started pairing." : "Android refused to start pairing.");
            if (ok) {
                setStatus("Pairing… accept the pairing message if one shows.\nกำลังจับคู่… กดยอมรับถ้ามีข้อความขึ้น", 0);
            } else {
                showFallback("Pairing didn't start.");
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            addLog("Permission given.");
            startConnect();
        } else {
            addLog("Permission not given.");
            setStatus("The app needs the Nearby devices permission to pair with the speaker.", 2);
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_BT_ON) {
            refreshLines();
            if (result == RESULT_OK) startConnect();
            else setStatus("Bluetooth is still off.", 2);
        }
    }

    private void listen() {
        if (receiverOn) return;
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(receiver, f);
        receiverOn = true;
        if (a2dp == null) {
            bt.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    a2dp = (BluetoothA2dp) proxy;
                    if (waitingForProxy != null) {
                        BluetoothDevice d = waitingForProxy;
                        waitingForProxy = null;
                        connectAudio(d);
                    }
                }
                @Override public void onServiceDisconnected(int profile) { a2dp = null; }
            }, BluetoothProfile.A2DP);
        }
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @SuppressWarnings("deprecation")
        @Override
        public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d == null || address == null || !address.equalsIgnoreCase(d.getAddress())) return;
            String action = i.getAction();
            if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                int prev = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1);
                if (s == BluetoothDevice.BOND_BONDED) {
                    String n = d.getName();
                    if (n != null) {
                        speakerName = n;
                        prefs.edit().putString("name", n).apply();
                        showSpeaker();
                    }
                    addLog("Paired.");
                    setStatus("Paired. Connecting sound…\nจับคู่แล้ว กำลังเชื่อมต่อเสียง…", 0);
                    connectAudio(d);
                } else if (s == BluetoothDevice.BOND_NONE && prev == BluetoothDevice.BOND_BONDING) {
                    addLog("Pairing failed.");
                    setStatus("Pairing failed. Turn the speaker on, hold its pairing button until the light "
                            + "blinks, then tap again.\nจับคู่ไม่สำเร็จ เปิดลำโพง กดปุ่ม Pairing ค้างจนไฟกะพริบ แล้วแตะใหม่", 2);
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                addLog("Bluetooth link to the speaker is up.");
            } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                int s = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                if (s == BluetoothProfile.STATE_CONNECTED) audioConnected();
                else if (s == BluetoothProfile.STATE_CONNECTING) addLog("Sound link connecting…");
            }
        }
    };

    private void connectAudio(BluetoothDevice d) {
        if (a2dp == null) {
            waitingForProxy = d;
            return;
        }
        if (a2dp.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED) {
            audioConnected();
            return;
        }
        // Android keeps this call for system apps. We try it; if it's refused, Android
        // usually connects the sound by itself after pairing, or one tap in settings does it.
        try {
            Method m = BluetoothA2dp.class.getMethod("connect", BluetoothDevice.class);
            Object r = m.invoke(a2dp, d);
            addLog("Asked Android to switch the sound (answer: " + r + ").");
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            addLog("Android didn't let the app switch the sound directly ("
                    + cause.getClass().getSimpleName() + "). Waiting for it to connect by itself.");
        }
        ui.postDelayed(() -> {
            if (audioDone) return;
            if (a2dp != null && a2dp.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED) {
                audioConnected();
            } else {
                showFallback("Paired, but the sound didn't switch by itself.");
            }
        }, AUDIO_WAIT_MS);
    }

    private void audioConnected() {
        if (audioDone) return;
        audioDone = true;
        addLog("Sound connected to the speaker.");
        setStatus("Connected. Sound plays on the speaker.\nเชื่อมต่อแล้ว เสียงออกที่ลำโพง", 1);
    }

    private void showFallback(String why) {
        addLog(why);
        setStatus(why + "\nOpen Bluetooth settings and tap " + (speakerName != null ? speakerName : "the speaker")
                + " once.\nเปิดตั้งค่าบลูทูธ แล้วแตะชื่อลำโพงหนึ่งครั้ง", 2);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (receiverOn) {
            try { unregisterReceiver(receiver); } catch (Exception ignored) { }
        }
        if (a2dp != null && bt != null) bt.closeProfileProxy(BluetoothProfile.A2DP, a2dp);
    }
}
