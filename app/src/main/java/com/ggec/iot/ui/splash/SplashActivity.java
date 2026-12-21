package com.ggec.iot.ui.splash;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.ggec.iot.databinding.ActivitySplashBinding;
import com.ggec.iot.ui.common.YoUi;
import com.ggec.iot.ui.shell.MainActivity;

/**
 * 启动页 Activity，展示应用 Logo 并延迟跳转到主页。
 */
public class SplashActivity extends AppCompatActivity {

    private static final long SPLASH_DELAY_MS = 1500L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable jumpRunnable;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        YoUi.edgeToEdge(this);

        ActivitySplashBinding binding = ActivitySplashBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        jumpRunnable = this::navigateNextScreen;
        handler.postDelayed(jumpRunnable, SPLASH_DELAY_MS);
    }

    private void navigateNextScreen() {
        startActivity(new Intent(this, MainActivity.class));
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (jumpRunnable != null) {
            handler.removeCallbacks(jumpRunnable);
        }
    }
}
