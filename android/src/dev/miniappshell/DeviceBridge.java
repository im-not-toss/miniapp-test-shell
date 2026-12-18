package dev.miniappshell;

import android.Manifest;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 기기 로컬 실동작 헬퍼 — 명세 3.2 순서 2.
 * BridgeRouter가 와이어 계약 변환만 맡고, 실제 기기 접근은 여기로 모은다.
 * 권한 이름(SDK PermissionParams)과 안드로이드 런타임 권한의 매핑도 여기 정본이다.
 */
public class DeviceBridge {

    private final Context ctx;
    private final SharedPreferences storage;
    private final SharedPreferences permState;

    public DeviceBridge(Context ctx) {
        this.ctx = ctx;
        this.storage = ctx.getSharedPreferences("shell-storage", Context.MODE_PRIVATE);
        this.permState = ctx.getSharedPreferences("shell-permissions", Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------- 클립보드

    public String clipboardGet() {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return "";
        ClipData cd = cm.getPrimaryClip();
        if (cd == null || cd.getItemCount() == 0) return "";
        CharSequence t = cd.getItemAt(0).coerceToText(ctx);
        return t == null ? "" : t.toString();
    }

    public void clipboardSet(String text) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("shell", text));
    }

    // ------------------------------------------------------------- 스토리지

    public String storageGet(String key) {
        return storage.getString(key, null);
    }

    public void storageSet(String key, String value) {
        storage.edit().putString(key, value).apply();
    }

    public void storageRemove(String key) {
        storage.edit().remove(key).apply();
    }

    public void storageClear() {
        storage.edit().clear().apply();
    }

    public java.util.Map<String, ?> storageAll() {
        return storage.getAll();
    }

    // ------------------------------------------------------------- 네트워크

    /**
     * 2-13 getNetworkStatus. NetworkCapabilities 기반으로 판정한다
     * (deprecated getActiveNetworkInfo 폐기). 반환값은 SDK NetworkStatus
     * 유니온(OFFLINE|WIFI|2G|3G|4G|5G|WWAN|UNKNOWN) 안으로만 낸다.
     * 셀룰러 세대 판정은 TelephonyManager 데이터 네트워크 타입을 쓰되,
     * 권한이 없어 읽을 수 없으면 WWAN으로 돌려준다.
     */
    public String networkStatus() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return "UNKNOWN";
        Network network = cm.getActiveNetwork();
        if (network == null) return "OFFLINE";
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return "OFFLINE";
        }
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "WIFI";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
            return cellularGeneration();
        }
        return "UNKNOWN";
    }

    private String cellularGeneration() {
        try {
            android.telephony.TelephonyManager tm = (android.telephony.TelephonyManager)
                    ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return "WWAN";
            switch (tm.getDataNetworkType()) {
                case android.telephony.TelephonyManager.NETWORK_TYPE_NR:
                    return "5G";
                case android.telephony.TelephonyManager.NETWORK_TYPE_LTE:
                    return "4G";
                case android.telephony.TelephonyManager.NETWORK_TYPE_HSPA:
                case android.telephony.TelephonyManager.NETWORK_TYPE_HSDPA:
                case android.telephony.TelephonyManager.NETWORK_TYPE_HSUPA:
                case android.telephony.TelephonyManager.NETWORK_TYPE_HSPAP:
                case android.telephony.TelephonyManager.NETWORK_TYPE_UMTS:
                case android.telephony.TelephonyManager.NETWORK_TYPE_EVDO_0:
                case android.telephony.TelephonyManager.NETWORK_TYPE_EVDO_A:
                case android.telephony.TelephonyManager.NETWORK_TYPE_EVDO_B:
                case android.telephony.TelephonyManager.NETWORK_TYPE_EHRPD:
                    return "3G";
                case android.telephony.TelephonyManager.NETWORK_TYPE_GPRS:
                case android.telephony.TelephonyManager.NETWORK_TYPE_EDGE:
                case android.telephony.TelephonyManager.NETWORK_TYPE_CDMA:
                case android.telephony.TelephonyManager.NETWORK_TYPE_1xRTT:
                case android.telephony.TelephonyManager.NETWORK_TYPE_IDEN:
                    return "2G";
                default:
                    return "WWAN";
            }
        } catch (SecurityException e) {
            return "WWAN";
        }
    }

    // ------------------------------------------------------------- 햅틱

    public void haptic(String type) {
        Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator()) return;
        long[] pattern;
        switch (type == null ? "" : type) {
            case "success": pattern = new long[]{0, 30, 60, 30}; break;
            case "error": pattern = new long[]{0, 80, 60, 80}; break;
            case "wiggle": pattern = new long[]{0, 40, 40, 40, 40, 40}; break;
            case "confetti": pattern = new long[]{0, 20, 30, 20, 30, 20, 30, 40}; break;
            case "tickWeak": case "basicWeak": pattern = new long[]{0, 15}; break;
            case "tickMedium": case "basicMedium": case "softMedium": pattern = new long[]{0, 35}; break;
            case "tap": default: pattern = new long[]{0, 25}; break;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            v.vibrate(VibrationEffect.createWaveform(pattern, -1));
        } else {
            v.vibrate(pattern, -1);
        }
    }

    // ------------------------------------------------------------- 권한

    /** SDK 권한 이름 -> 안드로이드 런타임 권한 목록. 없으면 빈 배열(기기 권한과 무관한 게이트). */
    public static String[] androidPermissionsFor(String name, String access) {
        if (name == null) return new String[0];
        switch (name) {
            case "geolocation":
                return new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION};
            case "contacts":
                return new String[]{Manifest.permission.READ_CONTACTS};
            case "photos":
                if (Build.VERSION.SDK_INT >= 33) {
                    return new String[]{Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO};
                }
                return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
            case "camera":
                return new String[]{Manifest.permission.CAMERA};
            default: // clipboard 등 — 안드로이드 런타임 권한이 없는 게이트
                return new String[0];
        }
    }

    public boolean hasAndroidPermissions(String[] perms) {
        for (String p : perms) {
            if (ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) return true;
        }
        return perms.length == 0;
    }

    /** PermissionStatus: notDetermined | denied | allowed. requested 기록으로 앞 둘을 가른다. */
    public String permissionStatus(String name, String access, Profile profile) {
        String key = name + ":" + access;
        if (profile != null && profile.permissionDenied != null
                && !profile.permissionDenied.isEmpty()) {
            for (String d : profile.permissionDenied.split(",")) {
                if (key.equals(d.trim())) return "denied";
            }
        }
        String[] perms = androidPermissionsFor(name, access);
        if (perms.length == 0) return "allowed";
        if (hasAndroidPermissions(perms)) return "allowed";
        return permState.getBoolean("requested:" + key, false) ? "denied" : "notDetermined";
    }

    public void markPermissionRequested(String name, String access) {
        permState.edit().putBoolean("requested:" + name + ":" + access, true).apply();
    }

    // ------------------------------------------------------------- 위치

    public interface LocationCallback {
        void onLocation(JSONObject locationJson);
        void onError(String message);
    }

    public JSONObject locationToJson(Location loc, boolean fine) {
        try {
            JSONObject o = new JSONObject();
            o.put("timestamp", loc.getTime());
            o.put("accessLocation", fine ? "FINE" : "COARSE");
            JSONObject c = new JSONObject();
            c.put("latitude", loc.getLatitude());
            c.put("longitude", loc.getLongitude());
            c.put("altitude", loc.getAltitude());
            c.put("accuracy", loc.hasAccuracy() ? loc.getAccuracy() : 0);
            c.put("altitudeAccuracy", 0);
            c.put("heading", loc.hasBearing() ? loc.getBearing() : 0);
            o.put("coords", c);
            return o;
        } catch (Exception e) {
            return null;
        }
    }

    @SuppressWarnings("MissingPermission")
    public void currentLocation(LocationCallback cb) {
        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            cb.onError("location unavailable");
            return;
        }
        boolean fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        Location best = null;
        for (String provider : lm.getProviders(true)) {
            try {
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            } catch (SecurityException ignored) {
            }
        }
        if (best != null) {
            cb.onLocation(locationToJson(best, fine));
            return;
        }
        try {
            String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
            lm.requestSingleUpdate(provider, new LocationListener() {
                @Override public void onLocationChanged(Location l) {
                    cb.onLocation(locationToJson(l, fine));
                }
                @Override public void onStatusChanged(String p, int s, Bundle b) { }
                @Override public void onProviderEnabled(String p) { }
                @Override public void onProviderDisabled(String p) {
                    cb.onError("location provider disabled");
                }
            }, ctx.getMainLooper());
        } catch (Exception e) {
            cb.onError(String.valueOf(e.getMessage()));
        }
    }

    @SuppressWarnings("MissingPermission")
    public LocationListener subscribeLocation(long intervalMs, LocationCallback cb) {
        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) {
            cb.onError("location unavailable");
            return null;
        }
        boolean fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location l) {
                cb.onLocation(locationToJson(l, fine));
            }
            @Override public void onStatusChanged(String p, int s, Bundle b) { }
            @Override public void onProviderEnabled(String p) { }
            @Override public void onProviderDisabled(String p) { }
        };
        try {
            String provider = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    ? LocationManager.GPS_PROVIDER : LocationManager.NETWORK_PROVIDER;
            lm.requestLocationUpdates(provider, Math.max(1000, intervalMs), 0, listener,
                    ctx.getMainLooper());
            Location last = lm.getLastKnownLocation(provider);
            if (last != null) cb.onLocation(locationToJson(last, fine));
        } catch (Exception e) {
            cb.onError(String.valueOf(e.getMessage()));
            return null;
        }
        return listener;
    }

    @SuppressWarnings("MissingPermission")
    public void unsubscribeLocation(LocationListener listener) {
        if (listener == null) return;
        LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        if (lm != null) {
            try {
                lm.removeUpdates(listener);
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------- 연락처

    public JSONObject fetchContacts(int size, int offset, String contains) throws Exception {
        List<JSONObject> all = new ArrayList<>();
        String selection = null;
        String[] selArgs = null;
        if (contains != null && !contains.isEmpty()) {
            selection = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " LIKE ?";
            selArgs = new String[]{"%" + contains + "%"};
        }
        try (Cursor cur = ctx.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER},
                selection, selArgs,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC")) {
            if (cur != null) {
                while (cur.moveToNext()) {
                    JSONObject e = new JSONObject();
                    e.put("name", cur.getString(0) == null ? "" : cur.getString(0));
                    e.put("phoneNumber", cur.getString(1) == null ? "" : cur.getString(1));
                    all.add(e);
                }
            }
        }
        JSONArray result = new JSONArray();
        int from = Math.max(0, offset);
        int to = Math.min(all.size(), from + Math.max(1, size));
        for (int i = from; i < to; i++) result.put(all.get(i));
        boolean done = to >= all.size();
        JSONObject out = new JSONObject();
        out.put("result", result);
        out.put("nextOffset", done ? JSONObject.NULL : to);
        out.put("done", done);
        return out;
    }

    // ------------------------------------------------------------- 사진

    /** MediaStore에서 최근 사진을 읽어 ImageResponse 배열을 만든다. */
    public JSONArray fetchAlbumPhotos(int maxCount, int maxWidth, boolean base64) throws Exception {
        JSONArray out = new JSONArray();
        Uri uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor cur = ctx.getContentResolver().query(uri,
                new String[]{MediaStore.Images.Media._ID},
                null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (cur == null) return out;
            while (cur.moveToNext() && out.length() < maxCount) {
                long id = cur.getLong(0);
                Uri item = Uri.withAppendedPath(uri, String.valueOf(id));
                JSONObject o = new JSONObject();
                o.put("id", String.valueOf(id));
                o.put("dataUri", base64 ? imageDataUri(item, maxWidth)
                        : item.toString());
                out.put(o);
            }
        }
        return out;
    }

    /** 선택/촬영된 이미지 Uri를 계약 형태({id, dataUri})로 변환한다. */
    public JSONObject imageResponse(Uri item, int maxWidth, boolean base64, String idHint) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", idHint != null ? idHint : String.valueOf(Math.abs(item.toString().hashCode())));
        o.put("dataUri", base64 ? imageDataUri(item, maxWidth) : item.toString());
        return o;
    }

    public String imageDataUri(Uri item, int maxWidth) throws Exception {
        Bitmap bmp;
        int width = probeWidth(item);
        int sample = 1;
        if (maxWidth > 0 && width > maxWidth) {
            while (width / sample > maxWidth) sample *= 2;
        }
        try (InputStream is = ctx.getContentResolver().openInputStream(item)) {
            if (is == null) throw new Exception("이미지를 열지 못했어요");
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            bmp = BitmapFactory.decodeStream(is, null, opts);
        }
        if (bmp == null) throw new Exception("이미지를 읽지 못했어요");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos);
        return "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
    }

    private int probeWidth(Uri item) {
        try (InputStream is = ctx.getContentResolver().openInputStream(item)) {
            if (is == null) return 0;
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(is, null, probe);
            return probe.outWidth;
        } catch (Exception e) {
            return 0;
        }
    }
}
