package com.shan.btkeyboard;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final float TAP_MOVEMENT_THRESHOLD = 10f;
    private static final float TRACKPAD_SENSITIVITY = 2.2f;
    private static final float TWO_FINGER_DP_PER_TICK = 18f;
    private static final int TWO_FINGER_MAX_TICKS_PER_EVENT = 30;

    private EditText typingBox;
    private TextView statusText;
    private LinearLayout connectionCard;
    private View portraitTrackpad;
    private ScrollBarHelper portraitScrollBarHelper;
    private ScrollBarHelper fullscreenScrollBarHelper;

    // ---- Bluetooth Serial (RFCOMM) mode ----
    private BtHelper btHelper;

    private int lastCursorPosition = 0;
    private boolean isFullscreenMode = false;
    private boolean longPressLocked = false;
    private boolean isPanelOpen = false;

    private float lastTouchX = 0;
    private float lastTouchY = 0;
    private float totalTouchMovement = 0f;

    private boolean twoFingerScrollActive = false;
    private float lastTwoFingerY = 0f;
    private long lastTwoFingerTime = 0L;
    private float twoFingerPending = 0f;

    private LinearLayout bottomPanel;
    private ImageButton floatingPanelButton;

    private final ActivityResultLauncher<Intent> voiceLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    ArrayList<String> matches = result.getData()
                            .getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                    if (matches != null && !matches.isEmpty()) {
                        typingBox.append(matches.get(0) + " ");
                    }
                }
            }
    );

    private final ActivityResultLauncher<String[]> btPermissionLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            result -> {
                if (!result.containsValue(false)) {
                    startBluetoothMode();
                } else {
                    Toast.makeText(this, "Bluetooth permission is needed", Toast.LENGTH_SHORT).show();
                }
            }
    );

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), true);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        setContentView(R.layout.activity_main);
        bindPortraitViews();
        setupRealtimeTyping();
        setupBackPressed();
    }

    private void bindPortraitViews() {
        typingBox = findViewById(R.id.typingBox);
        statusText = findViewById(R.id.statusText);
        connectionCard = findViewById(R.id.connectionCard);
        portraitTrackpad = findViewById(R.id.trackpad);
        floatingPanelButton = findViewById(R.id.floatingPanelButton);
        bottomPanel = findViewById(R.id.bottomPanel);

        Button bluetoothButton = findViewById(R.id.bluetoothButton);
        ImageButton micButton = findViewById(R.id.micButton);
        ImageButton logoutButton = findViewById(R.id.logoutButton);
        Button fullKeypadButton = findViewById(R.id.fullKeypadButton);
        Button closeTabsButton = findViewById(R.id.closeTabsButton);
        Button longPressButton = findViewById(R.id.longPressButton);
        Button rightClickButton = findViewById(R.id.rightClickButton);

        View scrollUp = findViewById(R.id.portraitScrollUp);
        View scrollTrack = findViewById(R.id.portraitScrollTrack);
        View scrollThumb = findViewById(R.id.portraitScrollThumb);
        View scrollDown = findViewById(R.id.portraitScrollDown);

        Button panelSelectAll = findViewById(R.id.panelSelectAllButton);
        Button panelCopy = findViewById(R.id.panelCopyButton);
        Button panelPaste = findViewById(R.id.panelPasteButton);
        Button panelDelete = findViewById(R.id.panelDeleteButton);
        Button panelPrintScreen = findViewById(R.id.panelPrintScreenButton);
        Button panelWindows = findViewById(R.id.panelWindowsButton);
        Button panelTab = findViewById(R.id.panelTabButton);
        Button panelDrag = findViewById(R.id.panelDragButton);
        Button panelCloseTab = findViewById(R.id.panelCloseTabButton);
        Button panelRightClick = findViewById(R.id.panelRightClickButton);
        Button panelSave = findViewById(R.id.panelSaveButton);
        Button panelEscape = findViewById(R.id.panelEscapeButton);
        Button closePanel = findViewById(R.id.closePanelButton);

        bluetoothButton.setOnClickListener(v -> onBluetoothButton());
        micButton.setOnClickListener(v -> startVoiceInput());
        logoutButton.setOnClickListener(v -> disconnect());
        fullKeypadButton.setOnClickListener(v -> enterFullscreenMode());
        closeTabsButton.setOnClickListener(v -> closeAllTabs());
        longPressButton.setOnClickListener(v -> toggleLongPress());
        rightClickButton.setOnClickListener(v -> sendInstruction("RIGHT_CLICK"));
        floatingPanelButton.setOnClickListener(v -> toggleBottomPanel());

        panelSelectAll.setOnClickListener(v -> sendInstruction("CTRL_A"));
        panelCopy.setOnClickListener(v -> sendInstruction("CTRL_C"));
        panelPaste.setOnClickListener(v -> sendInstruction("CTRL_V"));
        panelDelete.setOnClickListener(v -> sendInstruction("DELETE"));
        panelPrintScreen.setOnClickListener(v -> sendInstruction("PRINTSCREEN"));
        panelWindows.setOnClickListener(v -> sendInstruction("WINDOWS"));
        panelTab.setOnClickListener(v -> sendInstruction("TAB"));
        panelDrag.setOnClickListener(v -> toggleLongPress());
        panelCloseTab.setOnClickListener(v -> closeAllTabs());
        panelRightClick.setOnClickListener(v -> sendInstruction("RIGHT_CLICK"));
        panelSave.setOnClickListener(v -> sendInstruction("CTRL_S"));
        panelEscape.setOnClickListener(v -> sendInstruction("ESCAPE"));
        closePanel.setOnClickListener(v -> closeBottomPanel());

        portraitTrackpad.setOnTouchListener(this::handleTrackpadTouch);

        portraitScrollBarHelper = new ScrollBarHelper(scrollTrack, scrollThumb, scrollUp, scrollDown,
                new ScrollBarHelper.ScrollListener() {
                    @Override public void onScrollUp(int amount) { sendInstruction("SCROLL_UP:" + amount); }
                    @Override public void onScrollDown(int amount) { sendInstruction("SCROLL_DOWN:" + amount); }
                    @Override public void onScrollUnits(int unitsDown) { sendInstruction("SCROLL_UNITS:" + unitsDown); }
                });

        setBottomPanelHeight();
    }

    private void setBottomPanelHeight() {
        bottomPanel.post(() -> {
            View rootView = bottomPanel.getRootView();
            int screenHeight = rootView.getHeight();
            int panelHeight = (int) (screenHeight * 0.65);
            ViewGroup.LayoutParams params = bottomPanel.getLayoutParams();
            params.height = panelHeight;
            bottomPanel.setLayoutParams(params);
        });
    }

    private void toggleBottomPanel() {
        if (isPanelOpen) {
            closeBottomPanel();
        } else {
            openBottomPanel();
        }
    }

    private void openBottomPanel() {
        if (isPanelOpen) return;
        isPanelOpen = true;
        bottomPanel.setVisibility(View.VISIBLE);
        bottomPanel.setAlpha(0f);
        bottomPanel.animate().alpha(1f).setDuration(300).start();
    }

    private void closeBottomPanel() {
        if (!isPanelOpen) return;
        isPanelOpen = false;
        bottomPanel.animate().alpha(0f).setDuration(300)
                .withEndAction(() -> bottomPanel.setVisibility(View.GONE)).start();
    }

    private void setupBackPressed() {
        OnBackPressedCallback callback = new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (isFullscreenMode) {
                    exitFullscreenMode();
                } else if (isPanelOpen) {
                    closeBottomPanel();
                } else {
                    finish();
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, callback);
    }

    private void disconnect() {
        if (btHelper != null) btHelper.disconnect();
        runOnUiThread(() -> {
            statusText.setText("Not connected");
            connectionCard.setVisibility(View.VISIBLE);
            Toast.makeText(MainActivity.this, "Disconnected", Toast.LENGTH_SHORT).show();
        });
    }

    // ------------------------------------------------------------------
    // Bluetooth connection
    // ------------------------------------------------------------------

    private void onBluetoothButton() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            boolean connectOk = ContextCompat.checkSelfPermission(this,
                    Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
            boolean scanOk = ContextCompat.checkSelfPermission(this,
                    Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
            if (!connectOk || !scanOk) {
                btPermissionLauncher.launch(new String[]{
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                });
                return;
            }
        }
        startBluetoothMode();
    }

    private void startBluetoothMode() {
        if (btHelper == null) {
            btHelper = new BtHelper(this, (text, connected) -> {
                statusText.setText(text);
                if (connected) {
                    connectionCard.setVisibility(View.GONE);
                } else {
                    connectionCard.setVisibility(View.VISIBLE);
                }
            });
        }
        if (!btHelper.isBluetoothEnabled()) {
            Toast.makeText(this, "Turn Bluetooth on, then try again", Toast.LENGTH_SHORT).show();
            return;
        }
        showPairedDevicesDialog();
    }

    @SuppressLint("MissingPermission")
    private void showPairedDevicesDialog() {
        if (btHelper == null) return;
        final List<BluetoothDevice> devices = btHelper.getPairedDevices();
        String[] names = new String[devices.size() + 1];
        for (int i = 0; i < devices.size(); i++) {
            names[i] = BtHelper.nameOf(devices.get(i));
        }
        names[devices.size()] = "PC not listed? Pair PC in Bluetooth Settings first";

        new AlertDialog.Builder(this)
                .setTitle("Choose your PC")
                .setItems(names, (dialog, which) -> {
                    if (which < devices.size()) {
                        btHelper.connect(devices.get(which));
                    } else {
                        Intent discoverable = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
                        discoverable.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120);
                        startActivity(discoverable);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private boolean isBluetoothConnected() {
        return btHelper != null && btHelper.isConnected();
    }

    // ------------------------------------------------------------------
    // Fullscreen trackpad
    // ------------------------------------------------------------------

    private void enterFullscreenMode() {
        if (!isBluetoothConnected()) {
            Toast.makeText(this, "Connect to PC first", Toast.LENGTH_SHORT).show();
            return;
        }

        if (portraitScrollBarHelper != null) portraitScrollBarHelper.stop();
        closeBottomPanel();
        isFullscreenMode = true;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        setContentView(R.layout.activity_trackpad_fullscreen_v3);

        TextView fullscreenStatusText = findViewById(R.id.fullscreenStatusText);
        View fullscreenTrackpad = findViewById(R.id.fullscreenTrackpad);
        ImageButton exitButton = findViewById(R.id.exitFullscreenButton);
        Button fullscreenRightClick = findViewById(R.id.fullscreenRightClickButton);
        Button fullscreenLongPress = findViewById(R.id.fullscreenLongPressButton);
        Button fullscreenCloseTabs = findViewById(R.id.fullscreenCloseTabsButton);

        View scrollUp = findViewById(R.id.fullscreenScrollUp);
        View scrollTrack = findViewById(R.id.fullscreenScrollTrack);
        View scrollThumb = findViewById(R.id.fullscreenScrollThumb);
        View scrollDown = findViewById(R.id.fullscreenScrollDown);

        fullscreenStatusText.setText(statusText.getText());
        exitButton.setOnClickListener(v -> exitFullscreenMode());
        fullscreenRightClick.setOnClickListener(v -> sendInstruction("RIGHT_CLICK"));
        fullscreenLongPress.setOnClickListener(v -> toggleLongPress());
        fullscreenCloseTabs.setOnClickListener(v -> closeAllTabs());
        fullscreenTrackpad.setOnTouchListener(this::handleTrackpadTouch);

        fullscreenScrollBarHelper = new ScrollBarHelper(scrollTrack, scrollThumb, scrollUp, scrollDown,
                new ScrollBarHelper.ScrollListener() {
                    @Override public void onScrollUp(int amount) { sendInstruction("SCROLL_UP:" + amount); }
                    @Override public void onScrollDown(int amount) { sendInstruction("SCROLL_DOWN:" + amount); }
                    @Override public void onScrollUnits(int unitsDown) { sendInstruction("SCROLL_UNITS:" + unitsDown); }
                });
    }

    private void exitFullscreenMode() {
        if (fullscreenScrollBarHelper != null) fullscreenScrollBarHelper.stop();
        isFullscreenMode = false;
        isPanelOpen = false;
        stopLongPress();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        setContentView(R.layout.activity_main);
        bindPortraitViews();
        setupRealtimeTyping();

        if (isBluetoothConnected()) {
            statusText.setText("Connected (Full Screen Exit)");
            connectionCard.setVisibility(View.GONE);
        }
    }

    // ------------------------------------------------------------------
    // Trackpad touch handling
    // ------------------------------------------------------------------

    private boolean handleTrackpadTouch(View v, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                totalTouchMovement = 0f;
                twoFingerScrollActive = false;
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                if (event.getPointerCount() == 2) {
                    twoFingerScrollActive = true;
                    lastTwoFingerY = averageY(event);
                    lastTwoFingerTime = event.getEventTime();
                    twoFingerPending = 0f;
                    totalTouchMovement = TAP_MOVEMENT_THRESHOLD;
                }
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (twoFingerScrollActive && event.getPointerCount() >= 2) {
                    float avgY = averageY(event);
                    long now = event.getEventTime();
                    long dt = Math.max(1L, now - lastTwoFingerTime);
                    float dy = avgY - lastTwoFingerY;
                    lastTwoFingerY = avgY;
                    lastTwoFingerTime = now;

                    float density = getResources().getDisplayMetrics().density;
                    float speed = Math.abs(dy) / dt * 1000f;
                    twoFingerPending += dy * ScrollBarHelper.gainFor(speed, density);

                    float pxPerTick = TWO_FINGER_DP_PER_TICK * density;
                    int ticks = (int) (Math.abs(twoFingerPending) / pxPerTick);
                    if (ticks > 0) {
                        ticks = Math.min(ticks, TWO_FINGER_MAX_TICKS_PER_EVENT);
                        if (twoFingerPending > 0) {
                            sendInstruction("SCROLL_UP:" + ticks);
                            twoFingerPending -= ticks * pxPerTick;
                        } else {
                            sendInstruction("SCROLL_DOWN:" + ticks);
                            twoFingerPending += ticks * pxPerTick;
                        }
                    }
                    return true;
                }

                float dx = event.getX() - lastTouchX;
                float dy = event.getY() - lastTouchY;
                totalTouchMovement += Math.abs(dx) + Math.abs(dy);
                if (Math.abs(dx) > 1 || Math.abs(dy) > 1) {
                    int moveX = Math.round(dx * TRACKPAD_SENSITIVITY);
                    int moveY = Math.round(dy * TRACKPAD_SENSITIVITY);
                    sendInstruction("MOVE:" + moveX + ":" + moveY);
                    lastTouchX = event.getX();
                    lastTouchY = event.getY();
                }
                return true;
            }

            case MotionEvent.ACTION_POINTER_UP:
                if (event.getPointerCount() <= 2) {
                    twoFingerScrollActive = false;
                    twoFingerPending = 0f;
                    int remaining = (event.getActionIndex() == 0) ? 1 : 0;
                    if (remaining < event.getPointerCount()) {
                        lastTouchX = event.getX(remaining);
                        lastTouchY = event.getY(remaining);
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
                twoFingerScrollActive = false;
                twoFingerPending = 0f;
                if (totalTouchMovement < TAP_MOVEMENT_THRESHOLD) {
                    sendInstruction("LEFT_CLICK");
                }
                return true;
        }
        return false;
    }

    private float averageY(MotionEvent event) {
        int count = Math.min(2, event.getPointerCount());
        float sum = 0f;
        for (int i = 0; i < count; i++) sum += event.getY(i);
        return sum / count;
    }

    private void toggleLongPress() {
        if (longPressLocked) {
            stopLongPress();
        } else {
            startLongPress();
        }
    }

    private void startLongPress() {
        if (longPressLocked) return;
        longPressLocked = true;
        sendInstruction("MOUSE_DOWN");
    }

    private void stopLongPress() {
        if (!longPressLocked) return;
        longPressLocked = false;
        sendInstruction("MOUSE_UP");
    }

    private void closeAllTabs() {
        sendInstruction("CLOSE_ALL");
    }

    // ------------------------------------------------------------------
    // Typing + voice
    // ------------------------------------------------------------------

    private void setupRealtimeTyping() {
        typingBox = findViewById(R.id.typingBox);
        lastCursorPosition = 0;
        typingBox.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                moveCursorTo(start);
                for (int i = 0; i < before; i++) sendInstruction("DELETE");
                for (int i = start; i < start + count; i++) sendCharacter(s.charAt(i));
                lastCursorPosition = start + count;
            }

            @Override public void afterTextChanged(Editable editable) {}
        });
    }

    private void moveCursorTo(int targetPosition) {
        int diff = targetPosition - lastCursorPosition;
        if (diff > 0) {
            for (int i = 0; i < diff; i++) sendInstruction("RIGHT");
        } else if (diff < 0) {
            for (int i = 0; i < -diff; i++) sendInstruction("LEFT");
        }
        lastCursorPosition = targetPosition;
    }

    private void startVoiceInput() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault());
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak now...");
        try {
            voiceLauncher.launch(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Voice input not available", Toast.LENGTH_SHORT).show();
        }
    }

    private void sendCharacter(char c) {
        if (c == ' ') sendInstruction("SPACE");
        else if (c == '\n') sendInstruction("ENTER");
        else sendInstruction(String.valueOf(c));
    }

    // ------------------------------------------------------------------
    // Sending (Bluetooth)
    // ------------------------------------------------------------------

    private void sendInstruction(String instruction) {
        if (btHelper != null && btHelper.isConnected()) {
            btHelper.sendInstruction(instruction);
        } else {
            Toast.makeText(this, "Not connected", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopLongPress();
        if (portraitScrollBarHelper != null) portraitScrollBarHelper.stop();
        if (fullscreenScrollBarHelper != null) fullscreenScrollBarHelper.stop();
        if (btHelper != null) btHelper.stop();
    }
}