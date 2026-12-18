package vn.tiachop.tv;

import android.content.SharedPreferences;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import javax.net.ssl.HttpsURLConnection;

final class UiUpdater {
    static final String SITE="https://cmhnst.github.io/TiaChop-TV/";
    static final String PUBLIC_KEY="MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEArflxAXkDscr11CIyZjqaq8RczcHi/SkZtoh6aW81eM45OKIuxqOcN+xCvv8roIQkEo8DGcf2vKWj6jsjKXATvDnZFBDJ58aE40F5HV8/NcutDiKx8NGqqj1WwUZ0HTYVC86j0Zl6QZI8vKRtqykh+erJjG9UK+TmpD7Zk7ZAr6wxTXx9lTib5FBKqxIQGuBNSk1QRmHLQfYQNYCcAirMpB1YN3Tg8ligA5Vq4cFsHzuILN+iOp/6xvXjsFM6YzwJJ2eStMgDVoJ3ndQ9pfbz5un5S0AUFaMFgi3Tr+UssfffzFkyp/Gouo3/dgF6nXm3gaQ9FSMDBV7uaAp7HnmipRwBAeElJVo440PSDLY6UwGQEHQMYHxqLXst8Hslb1NCh56VSg7UrrKoGwODD/IbXGBiWyIEfdn52yOCiySVAIV3xEN5GEoGWOdj9SLEiGleYfGfaHsTmWfhW96xOjMBo3P8ktpnaVdj7CBRL0U0kezkHxhvAaf4cWpMjlybWkaBAgMBAAE=";
    static final int NATIVE_VERSION=4;
    static final int MAX_UI=512*1024;
    static final class Bundle {
        final int version, apkVersion;
        final String manifest, html, apkUrl;
        Bundle(int version,int apkVersion,String manifest,String html,String apkUrl){
            this.version=version;this.apkVersion=apkVersion;this.manifest=manifest;this.html=html;this.apkUrl=apkUrl;
        }
    }
    static byte[] get(String url,int max)throws Exception{
        HttpsURLConnection c=(HttpsURLConnection)new URL(url).openConnection();
        c.setConnectTimeout(7000);c.setReadTimeout(7000);c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        try{if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode());
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Gói quá lớn");out.write(b,0,n);}return out.toByteArray();
            }
        }finally{c.disconnect();}
    }
    static String digest(byte[] data)throws Exception{
        StringBuilder s=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(data))s.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return s.toString();
    }
    static JSONObject checkManifest(String manifest)throws Exception{
        JSONObject j=new JSONObject(manifest);int version=j.getInt("version"), apkVersion=j.getInt("apkVersion");
        String sha=j.getString("sha256"),url=j.getString("apkUrl");
        if(version<1||apkVersion<1||!sha.matches("[a-f0-9]{64}")||!url.startsWith(SITE)||url.contains("?")||url.contains("#")||url.contains(".."))throw new IOException("Manifest không hợp lệ");
        PublicKey key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(Base64.decode(PUBLIC_KEY,Base64.DEFAULT)));
        Signature sig=Signature.getInstance("SHA256withRSA");sig.initVerify(key);
        sig.update((version+"\n"+sha+"\n"+apkVersion+"\n"+url).getBytes(StandardCharsets.UTF_8));
        if(!sig.verify(Base64.decode(j.getString("signature"),Base64.DEFAULT)))throw new IOException("Chữ ký cập nhật không hợp lệ");
        return j;
    }
    static Bundle verify(String manifest,byte[] bytes)throws Exception{
        JSONObject j=checkManifest(manifest);
        if(bytes.length==0||bytes.length>MAX_UI||!digest(bytes).equals(j.getString("sha256")))throw new IOException("Sai mã kiểm tra giao diện");
        String html=new String(bytes,StandardCharsets.UTF_8);
        return new Bundle(j.getInt("version"),j.getInt("apkVersion"),manifest,html,j.getString("apkUrl"));
    }
    static Bundle cached(SharedPreferences prefs){
        try{String m=prefs.getString("otaManifest",""),h=prefs.getString("otaHtml","");return verify(m,h.getBytes(StandardCharsets.UTF_8));}catch(Exception ignored){return null;}
    }
    static Bundle download()throws Exception{
        String m=new String(get(SITE+"ota/manifest.json",8192),StandardCharsets.UTF_8);checkManifest(m);
        return verify(m,get(SITE+"ota/display.html",MAX_UI));
    }
    static boolean persist(SharedPreferences prefs,Bundle b){return prefs.edit().putString("otaManifest",b.manifest).putString("otaHtml",b.html).commit();}
}
