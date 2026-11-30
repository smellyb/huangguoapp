package com.huangguo.app;

import android.os.Bundle;
import android.content.res.Configuration;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.BridgeActivity;
import com.huangguo.app.plugins.Media3PlayerPlugin;

public class MainActivity extends BridgeActivity {
    private boolean playerImmersive;
    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(Media3PlayerPlugin.class);
        super.onCreate(savedInstanceState);
    }

    public void setPlayerImmersive(boolean enabled) {
        playerImmersive = enabled;
        applyPlayerSystemBars();
    }

    private void applyPlayerSystemBars() {
        if (getSupportActionBar() != null) getSupportActionBar().hide();
        // Capacitor 8 manages edge-to-edge and safe area insets for both modes.
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(
            getWindow(), getWindow().getDecorView()
        );
        controller.setSystemBarsBehavior(playerImmersive
            ? WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            : WindowInsetsControllerCompat.BEHAVIOR_DEFAULT);
        if (playerImmersive) controller.hide(WindowInsetsCompat.Type.systemBars());
        else controller.show(WindowInsetsCompat.Type.systemBars());
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && playerImmersive) applyPlayerSystemBars();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        getWindow().getDecorView().post(this::applyPlayerSystemBars);
    }
}
