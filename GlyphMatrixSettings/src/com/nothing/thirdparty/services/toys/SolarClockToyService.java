/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nothing.thirdparty.services.toys;

import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.view.animation.PathInterpolator;

import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

import com.nothing.thirdparty.constants.Constants;
import com.nothing.thirdparty.render.GlyphMatrixUtils;

/** Solar clock toy showing sun position based on time and location. */
public class SolarClockToyService extends BaseToyService {
    private final PathInterpolator mSolarInterpolator = new PathInterpolator(0.33f, 1.0f, 0.68f, 1.0f);
    private List<int[]> mSolar;
    private Double mSolarLatitude;
    private Double mSolarLongitude;
    private String mSolarCity = "";

    @Override
    protected void onToyCreate() {
        mSolar = readCsv(Constants.RAW_SOLAR_POSITIONS);
        resolveSolarLocation();
    }

    @Override
    protected void onChange() {
        drawSolar();
    }

    @Override
    protected void onAod() {
        mAod = true;
        if (mSolar != null && !mSolar.isEmpty()) {
            drawSolar();
        } else {
            draw(GlyphMatrixUtils.EMPTY_FRAME);
        }
    }

    private void drawSolar() {
        if (mSolar == null || mSolar.isEmpty()) return;
        ZonedDateTime now = ZonedDateTime.now();
        long sunrise;
        long sunset;
        if (mSolarLatitude != null && mSolarLongitude != null) {
            long[] bounds = calculateSunriseSunset(System.currentTimeMillis(), mSolarLatitude, mSolarLongitude);
            sunrise = bounds[0]; sunset = bounds[1];
        } else {
            ZoneId zone = now.getZone();
            sunrise = now.toLocalDate().atTime(7, 0).atZone(zone).toInstant().toEpochMilli();
            sunset = now.toLocalDate().atTime(18, 0).atZone(zone).toInstant().toEpochMilli();
        }
        long midnight = now.toLocalDate().atStartOfDay(now.getZone()).toInstant().toEpochMilli();
        long nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(now.getZone()).toInstant().toEpochMilli();
        long current = System.currentTimeMillis();
        long noon = (sunrise + sunset) / 2;
        int index;
        if (current >= noon && current <= sunset) index = rangeStep(current, noon, sunset, 17);
        else if (current > sunset && current <= nextMidnight)
            index = 18 + rangeStep(current, sunset, nextMidnight, 8);
        else if (current >= midnight && current <= sunrise)
            index = 27 + rangeStep(current, midnight, sunrise, 6);
        else if (current >= sunrise && current < noon)
            index = 34 + rangeStep(current, sunrise, noon, 17);
        else index = 51;
        index = Math.max(0, Math.min(51, index));
        final int solarIndex = index;
        mHandler.removeCallbacksAndMessages(null);
        if (mAod) {
            draw(mSolar.get(solarIndex % mSolar.size()));
            return;
        }
        final int[] step = {0};
        mHandler.post(new Runnable() {
            @Override public void run() {
                int easedStep = Math.round(mSolarInterpolator.getInterpolation(step[0] / 39f) * 39f);
                draw(mSolar.get((solarIndex + 13 + easedStep) % mSolar.size()));
                if (step[0]++ < 39) mHandler.postDelayed(this, 25);
            }
        });
    }

    private static int rangeStep(long time, long start, long end, int steps) {
        if (end <= start) return 0;
        return (int) (((time - start) / (double) (end - start)) * steps);
    }

    private void resolveSolarLocation() {
        String timezoneId = TimeZone.getDefault().getID();
        int slash = timezoneId.indexOf('/');
        mSolarCity = slash >= 0 ? timezoneId.substring(slash + 1).replace('_', ' ') : timezoneId;
        SharedPreferences solarPrefs = getSharedPreferences("solar_sp", MODE_PRIVATE);
        String cachedCity = solarPrefs.getString("city_name", "");
        String cachedLocation = solarPrefs.getString("location", "");
        if (mSolarCity.equals(cachedCity) && cachedLocation != null) {
            String[] coords = cachedLocation.split("_");
            if (coords.length == 2) {
                try {
                    mSolarLatitude = Double.parseDouble(coords[0]);
                    mSolarLongitude = Double.parseDouble(coords[1]);
                    return;
                } catch (NumberFormatException ignored) {}
            }
        }
        try {
            LocationManager locationManager = getSystemService(LocationManager.class);
            if (locationManager != null && locationManager.isLocationEnabled()
                    && (checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                List<String> providers = locationManager.getProviders(true);
                String provider = providers.contains("network") ? "network"
                        : providers.contains("gps") ? "gps" : "passive";
                Location last = locationManager.getLastKnownLocation(provider);
                if (last != null) {
                    mSolarLatitude = last.getLatitude(); mSolarLongitude = last.getLongitude();
                    return;
                }
            }
        } catch (Exception ignored) {}
        if (!Geocoder.isPresent() || mSolarCity.isEmpty()) return;
        try {
            new Geocoder(this, Locale.getDefault()).getFromLocationName(mSolarCity, 1, addresses -> {
                if (addresses == null || addresses.isEmpty()) return;
                Address address = addresses.get(0);
                final double lat = address.getLatitude();
                final double lon = address.getLongitude();
                mHandler.post(() -> {
                    mSolarLatitude = lat;
                    mSolarLongitude = lon;
                    solarPrefs.edit()
                            .putString("city_name", mSolarCity)
                            .putString("location", lat + "_" + lon).apply();
                    drawSolar();
                });
            });
        } catch (Exception ignored) {}
    }

    // Port of the sunrise/sunset calculation used by the stock Solar Clock.
    private static long[] calculateSunriseSunset(long timestamp, double latitude, double longitude) {
        float day = (timestamp - 946728000000L) / (float) 86400000L;
        double meanAnomaly = 0.01720197f * day + 6.240059968;
        double solarLongitude = meanAnomaly + 0.0334196f * Math.sin(meanAnomaly)
                + 3.49066e-4f * Math.sin(2 * meanAnomaly) + 5.236e-6f * Math.sin(3 * meanAnomaly)
                + 1.796593063 + Math.PI;
        double longitudeOffset = -longitude / 360.0;
        float roundedDay = Math.round((day - 9.0e-4f) - longitudeOffset);
        roundedDay += 9.0e-4f;
        double days = roundedDay + longitudeOffset
                + Math.sin(meanAnomaly) * 0.0053 - Math.sin(2 * solarLongitude) * 0.0069;
        double declination = Math.asin(Math.sin(solarLongitude) * Math.sin(0.40927971));
        double lat = 0.017453292f * latitude;
        double cosHourAngle = (Math.sin(-0.104719755) - Math.sin(lat) * Math.sin(declination))
                / (Math.cos(lat) * Math.cos(declination));
        if (cosHourAngle >= 1 || cosHourAngle <= -1) {
            return new long[]{-1L, -1L};
        }
        double hourAngle = (float) (Math.acos(cosHourAngle) / (2 * Math.PI));
        long sunrise = Math.round((days - hourAngle) * 86400000.0) + 946728000000L;
        long sunset = Math.round((days + hourAngle) * 86400000.0) + 946728000000L;
        return new long[]{sunrise, sunset};
    }
}
