package dev.relay.chat;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.Spinner;
import android.widget.Toast;

/**
 * App settings: background poll interval (HTTPS message checks).
 */
public class SettingsActivity extends Activity {
    private static final long[] INTERVAL_MS = {
            3000L, 5000L, 10000L, 15000L, 30000L, 60000L, 120000L
    };
    private static final String[] INTERVAL_LABELS = {
            "Every 3 seconds",
            "Every 5 seconds",
            "Every 10 seconds",
            "Every 15 seconds",
            "Every 30 seconds",
            "Every 1 minute",
            "Every 2 minutes"
    };

    private Spinner pollSpinner;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        setTitle("Settings");

        pollSpinner = findViewById(R.id.poll_interval);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                this, android.R.layout.simple_spinner_dropdown_item, INTERVAL_LABELS);
        pollSpinner.setAdapter(adapter);

        long current = getSharedPreferences(RelayNotifyService.PREFS, MODE_PRIVATE)
                .getLong(RelayNotifyService.KEY_POLL_MS, RelayNotifyService.DEFAULT_POLL_MS);
        pollSpinner.setSelection(indexFor(current));

        Button save = findViewById(R.id.btn_save);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                long ms = INTERVAL_MS[pollSpinner.getSelectedItemPosition()];
                SharedPreferences.Editor ed = getSharedPreferences(RelayNotifyService.PREFS, MODE_PRIVATE).edit();
                ed.putLong(RelayNotifyService.KEY_POLL_MS, ms);
                ed.apply();
                RelayNotifyService.restart(SettingsActivity.this);
                Toast.makeText(SettingsActivity.this,
                        "Saved · checking every " + labelFor(ms),
                        Toast.LENGTH_SHORT).show();
                finish();
            }
        });

        findViewById(R.id.btn_test).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                RelayNotifyService.test(SettingsActivity.this);
            }
        });

        findViewById(R.id.btn_notif_settings).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(intent);
            }
        });
    }

    private static int indexFor(long ms) {
        for (int i = 0; i < INTERVAL_MS.length; i++) {
            if (INTERVAL_MS[i] == ms) return i;
        }
        // nearest
        int best = 0;
        long bestDiff = Math.abs(INTERVAL_MS[0] - ms);
        for (int i = 1; i < INTERVAL_MS.length; i++) {
            long d = Math.abs(INTERVAL_MS[i] - ms);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best;
    }

    private static String labelFor(long ms) {
        int i = indexFor(ms);
        return INTERVAL_LABELS[i].replace("Every ", "");
    }
}
