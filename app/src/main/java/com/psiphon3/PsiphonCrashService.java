/*
 * Copyright (c) 2022, Psiphon Inc.
 * All rights reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package com.psiphon3;

import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;


import com.psiphon3.log.MyLog;
import com.psiphon3.psiphonlibrary.EmbeddedValues;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Locale;

import ru.ivanarh.jndcrash.NDCrashService;

public class PsiphonCrashService extends NDCrashService {
    private static final String NOTIFICATION_NATIVE_CRASH_CHANNEL_ID = "notificationNativeCrashChannelId";

    @Override
    public void onCreate() {
        super.onCreate();

        // The "app crashed" notification (which opened the removed feedback form) is gone;
        // drop its channel so it no longer shows in the app's notification settings.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager notificationManager =
                    (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (notificationManager != null) {
                notificationManager.deleteNotificationChannel(NOTIFICATION_NATIVE_CRASH_CHANNEL_ID);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return super.onStartCommand(intent, flags, startId);
    }

    public static String getStdRedirectPath(Context context) {
        return context.getFilesDir().getAbsolutePath() + "/stderr.tmp";
    }

    public static String getTempCrashReportPath(Context context) {
        return context.getFilesDir().getAbsolutePath() + "/crashreport.tmp";
    }

    @Override
    public void onCrash(String reportPath) {
        super.onCrash(reportPath);

        MyLog.e("PsiphonCrashService: received new native crash report.");

        File tmpCrashReportFile = new File(getTempCrashReportPath(this));

        // Append contents of the sderr redirect file to the temp crash report.
        File stdErrFile = new File(getStdRedirectPath(this));
        if (stdErrFile.exists() && tmpCrashReportFile.exists()) {
            try {
                BufferedWriter out = new BufferedWriter(new FileWriter(tmpCrashReportFile, true));
                BufferedReader in = new BufferedReader(new FileReader(stdErrFile));
                String str;

                // Record client version at the time of the report creation
                out.write(String.format(Locale.US, "\n\nClient version: %s\n\n", EmbeddedValues.CLIENT_VERSION));
                out.write("=================================================================\n");
                out.write("                              STDERR                             \n");
                out.write("=================================================================\n");

                while ((str = in.readLine()) != null) {
                    out.write(str);
                    out.newLine();
                }
                out.flush();
                out.close();

                in.close();

                stdErrFile.delete();
            } catch (IOException ignored) {
            }
        }
    }
}
