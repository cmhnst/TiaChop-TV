package vn.tiachop.tv;

import android.app.*;
import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import android.os.*;
import android.content.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import android.text.InputType;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    WebView screen;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile JSONObject state = new JSONObject();
    volatile ServerSocket server;
    volatile boolean running = true;
    final ExecutorService workers = Executors.newFixedThreadPool(4);
    final ScheduledExecutorService cloud = Executors.newSingleThreadScheduledExecutor();
    android.content.SharedPreferences prefs;
    String pin;
    static final String DEFAULT_DB="https://ai-tool-df544-default-rtdb.asia-southeast1.firebasedatabase.app";
    static final String DEFAULT_KEY="AIzaSyCnvOsd-5KLCyQAa-kpw1-wRlMdwHIo7xA";
    volatile long lastHeartbeat=0;
    String qrCacheId="", qrCache="";
    String tvId(){return prefs.getString("device","TV_01");}
    Bitmap qrBitmap(String device) throws Exception {
        String url="https://cmhnst.github.io/TiaChop-TV/?tv="+device;
        BitMatrix bits=new MultiFormatWriter().encode(url,BarcodeFormat.QR_CODE,320,320);
        Bitmap bmp=Bitmap.createBitmap(320,320,Bitmap.Config.ARGB_8888);
        int[] pixels=new int[320*320];
        for(int y=0;y<320;y++)for(int x=0;x<320;x++)pixels[y*320+x]=bits.get(x,y)?0xff000000:0xffffffff;
        bmp.setPixels(pixels,0,320,0,0,320,320);
        return bmp;
    }
    String qrData(){
        String device=tvId();
        if(device.equals(qrCacheId))return qrCache;
        try{Bitmap b=qrBitmap(device);ByteArrayOutputStream out=new ByteArrayOutputStream();b.compress(Bitmap.CompressFormat.PNG,100,out);b.recycle();qrCache="data:image/png;base64,"+android.util.Base64.encodeToString(out.toByteArray(),android.util.Base64.NO_WRAP);qrCacheId=device;return qrCache;}catch(Exception e){return "";}
    }
    void setCloudStatus(String value){if(!value.equals(cloudStatus)){cloudStatus=value;render();}}
    
    volatile String idToken="", refreshToken="", uid="";
    volatile long expiry=0;
    volatile int cloudGeneration=0;
    volatile String cloudStatus="Chưa cấu hình";
    volatile String lastCloud="";
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs=getSharedPreferences("display",MODE_PRIVATE);
        pin=prefs.getString("pin","");
        if(!prefs.contains("device")){
            byte[] random=new byte[3];new SecureRandom().nextBytes(random);
            String id=String.format(Locale.ROOT,"TV_%02X%02X%02X",random[0]&255,random[1]&255,random[2]&255);
            prefs.edit().putString("device",id).apply();
        }
        if(pin.isEmpty()){byte[] bytes=new byte[16];new SecureRandom().nextBytes(bytes);pin=android.util.Base64.encodeToString(bytes,android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);prefs.edit().putString("pin",pin).apply();}
        try {state=new JSONObject(prefs.getString("state","{}"));}catch(Exception ignored){}
        screen=new WebView(this);
        screen.getSettings().setJavaScriptEnabled(true);
        screen.getSettings().setAllowFileAccessFromFileURLs(false);
        screen.getSettings().setAllowUniversalAccessFromFileURLs(false);
        screen.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r){return !r.getUrl().toString().startsWith("file:///android_asset/");}
            @Override public void onPageFinished(WebView v,String url){render();}
        });
        setContentView(screen); immersive(); screen.loadUrl("file:///android_asset/display.html");
        new Thread(this::serve,"lan-http").start();
        cloud.scheduleWithFixedDelay(this::pollCloud,0,3,TimeUnit.SECONDS);
    }
    void immersive(){getWindow().getDecorView().setSystemUiVisibility(5894);}
    @Override public boolean onKeyDown(int key,KeyEvent e){
        if(key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_MENU){settings();return true;}
        return super.onKeyDown(key,e);
    }
    String localAddress(){
        try{for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces()))for(InetAddress a:Collections.list(n.getInetAddresses()))if(a instanceof Inet4Address && !a.isLoopbackAddress() && a.isSiteLocalAddress())return a.getHostAddress();}catch(Exception ignored){}
        return "Không có Wi-Fi";
    }
    void render(){ui.post(()->{if(screen!=null&&running)screen.evaluateJavascript("window.showState("+state.toString()+","+JSONObject.quote(localAddress())+","+JSONObject.quote(qrData())+","+JSONObject.quote(tvId())+","+JSONObject.quote(cloudStatus)+")",null);});}
    synchronized void update(JSONObject j){state=j;prefs.edit().putString("state",j.toString()).apply();render();}
    void settings(){
        LinearLayout p=new LinearLayout(this);p.setOrientation(1);p.setPadding(32,12,32,12);
        TextView info=new TextView(this);
        info.setText("ID TV: "+tvId()+"\nCloud: "+cloudStatus+"\nQuét mã QR bằng camera website để chọn TV. Cần đăng nhập cùng tài khoản.");
        p.addView(info);
        ImageView qr=new ImageView(this);
        try{qr.setImageBitmap(qrBitmap(tvId()));}catch(Exception ignored){}
        LinearLayout.LayoutParams qrParams=new LinearLayout.LayoutParams(220,220);
        qrParams.gravity=Gravity.CENTER_HORIZONTAL;qrParams.setMargins(0,8,0,8);p.addView(qr,qrParams);
        TextView lanInfo=new TextView(this);lanInfo.setText("Cùng Wi-Fi: http://"+localAddress()+":8765\nMã ghép nối LAN: "+pin);p.addView(lanInfo);
        EditText db=field(p,"URL Realtime Database (https://...firebaseio.com)",prefs.getString("db",DEFAULT_DB),false);
        EditText key=field(p,"Firebase Web API key",prefs.getString("key",DEFAULT_KEY),false);
        EditText email=field(p,"Email Firebase",prefs.getString("email",""),false);
        EditText pass=field(p,"Mật khẩu (không lưu trên TV)","",true);
        EditText device=field(p,"ID TV",prefs.getString("device","TV_01"),false);
        ScrollView scroll=new ScrollView(this);scroll.addView(p);
        new AlertDialog.Builder(this).setTitle("Tia Chớp TV – Kết nối").setView(scroll).setPositiveButton("Kết nối Cloud",(d,w)->{
            String base=db.getText().toString().trim().replaceAll("/+$","");
            String dev=device.getText().toString().trim();
            if(!base.matches("https://[A-Za-z0-9.-]+\\.(firebaseio\\.com|firebasedatabase\\.app)")||!dev.matches("[A-Za-z0-9_-]{1,40}")){Toast.makeText(this,"URL Firebase hoặc ID TV không hợp lệ",Toast.LENGTH_LONG).show();return;}
            prefs.edit().putString("db",base).putString("key",key.getText().toString().trim()).putString("email",email.getText().toString().trim()).putString("device",dev).apply();
            String secret=pass.getText().toString(), account=email.getText().toString().trim();
            int generation=++cloudGeneration; idToken="";refreshToken="";uid="";lastCloud="";lastHeartbeat=0;setCloudStatus("Đang đăng nhập");render();
            cloud.execute(()->{try{JSONObject body=new JSONObject().put("email",account).put("password",secret).put("returnSecureToken",true);
               JSONObject r=request("POST","https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key="+URLEncoder.encode(prefs.getString("key",DEFAULT_KEY),"UTF-8"),body.toString(),"application/json");
               if(generation!=cloudGeneration)return;
               idToken=r.getString("idToken");refreshToken=r.getString("refreshToken");uid=r.getString("localId");expiry=System.currentTimeMillis()+3500000;setCloudStatus("Đã kết nối");ui.post(()->Toast.makeText(this,"Đã đăng nhập Firebase",Toast.LENGTH_LONG).show());
            }catch(Exception ex){if(generation==cloudGeneration){setCloudStatus("Đăng nhập thất bại");ui.post(()->Toast.makeText(this,"Đăng nhập Firebase thất bại",Toast.LENGTH_LONG).show());}}});
        }).setNegativeButton("Đóng",null).setNeutralButton("Ngắt Cloud",(d,w)->{cloudGeneration++;idToken="";refreshToken="";uid="";setCloudStatus("Đã ngắt");}).show();
    }
    EditText field(LinearLayout p,String hint,String value,boolean password){EditText f=new EditText(this);f.setHint(hint);f.setText(value);f.setSingleLine();if(password)f.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);p.addView(f);return f;}
    JSONObject request(String method,String url,String body,String type)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setConnectTimeout(8000);c.setReadTimeout(8000);c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false);
        try{if(body!=null){c.setDoOutput(true);c.setRequestProperty("Content-Type",type);try(OutputStream o=c.getOutputStream()){o.write(body.getBytes(StandardCharsets.UTF_8));}}
        if(c.getResponseCode()!=200)throw new IOException("HTTP "+c.getResponseCode());try(InputStream in=c.getInputStream()){String str=new String(readLimited(in,4*1024*1024),StandardCharsets.UTF_8);return str.equals("null")?null:new JSONObject(str);}}finally{c.disconnect();}
    }
    void pollCloud(){
        if(idToken.isEmpty()||!running)return;
        int generation=cloudGeneration;
        try{
            if(System.currentTimeMillis()>expiry){JSONObject t=request("POST","https://securetoken.googleapis.com/v1/token?key="+URLEncoder.encode(prefs.getString("key",DEFAULT_KEY),"UTF-8"),"grant_type=refresh_token&refresh_token="+URLEncoder.encode(refreshToken,"UTF-8"),"application/x-www-form-urlencoded");if(generation!=cloudGeneration)return;idToken=t.getString("id_token");refreshToken=t.getString("refresh_token");expiry=System.currentTimeMillis()+3500000;}
            String root=prefs.getString("db",DEFAULT_DB)+"/users/"+uid+"/devices/"+tvId();
            String auth="?auth="+URLEncoder.encode(idToken,"UTF-8");
            String url=root+".json"+auth;
            if(System.currentTimeMillis()-lastHeartbeat>10000){
                JSONObject heartbeat=new JSONObject().put("at",new JSONObject().put(".sv","timestamp")).put("version","2.0");
                request("PUT",root+"/presence.json"+auth,heartbeat.toString(),"application/json");
                if(generation!=cloudGeneration)return;
                lastHeartbeat=System.currentTimeMillis();
            }
            JSONObject j=request("GET",url,null,null);
            if(generation!=cloudGeneration)return;
            if(j!=null){
                j.remove("presence");
                if(j.has("mode")&&!j.toString().equals(lastCloud)){lastCloud=j.toString();update(j);}
            }
            setCloudStatus("Đã kết nối");
        }catch(Exception e){setCloudStatus("Mất kết nối / kiểm tra Firebase");}
    }
    void serve(){
        try{server=new ServerSocket(8765);while(running){Socket s=server.accept();workers.execute(()->handle(s));}}catch(Exception ignored){}
    }
    static byte[] readLimited(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("too large");out.write(b,0,n);}return out.toByteArray();}
    String line(InputStream in)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();int c;while((c=in.read())!=-1&&c!=10){if(c!=13)b.write(c);if(b.size()>8192)throw new IOException("header");}return b.toString("UTF-8");}
    void handle(Socket s){
        try(Socket socket=s){socket.setSoTimeout(10000);InputStream in=socket.getInputStream();OutputStream out=socket.getOutputStream();String first=line(in);String[] parts=first.split(" ");if(parts.length<2)return;Map<String,String> headers=new HashMap<>();String l;int count=0;while(!(l=line(in)).isEmpty()){if(++count>50)return;int split=l.indexOf(':');if(split>0)headers.put(l.substring(0,split).toLowerCase(Locale.ROOT),l.substring(split+1).trim());}
        String path=parts[1];String method=parts[0];
        if(method.equals("GET")&&path.equals("/")){try(InputStream asset=getAssets().open("controller.html")){reply(out,200,"text/html; charset=utf-8",readLimited(asset,1024*1024));}return;}
        if(!pin.equals(headers.get("x-tv-pin"))){reply(out,403,"text/plain","Mã ghép nối không đúng".getBytes(StandardCharsets.UTF_8));return;}
        if(method.equals("GET")&&path.equals("/state")){reply(out,200,"application/json",state.toString().getBytes(StandardCharsets.UTF_8));return;}
        if(method.equals("POST")&&path.equals("/state")){
            int len=Integer.parseInt(headers.getOrDefault("content-length","0"));if(len<1||len>3500000){reply(out,413,"text/plain",new byte[0]);return;}
            byte[] b=new byte[len];int pos=0,n;while(pos<len&&(n=in.read(b,pos,len-pos))>0)pos+=n;if(pos!=len)return;
            JSONObject j=new JSONObject(new String(b,StandardCharsets.UTF_8));update(j);reply(out,200,"application/json","{\"ok\":true}".getBytes(StandardCharsets.UTF_8));return;
        }
        reply(out,404,"text/plain",new byte[0]);}catch(Exception ignored){}
    }
    void reply(OutputStream out,int code,String mime,byte[] b)throws IOException{String header="HTTP/1.1 "+code+" "+(code==200?"OK":"Error")+"\r\nContent-Type: "+mime+"\r\nContent-Length: "+b.length+"\r\nConnection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n\r\n";out.write(header.getBytes(StandardCharsets.US_ASCII));out.write(b);out.flush();}
    @Override protected void onDestroy(){running=false;try{if(server!=null)server.close();}catch(Exception ignored){}workers.shutdownNow();cloud.shutdownNow();super.onDestroy();}
}
