package com.atlas.bigmoe;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.view.WindowInsets;
import android.os.Build;
import android.graphics.Color;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_AUDIO = 41;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ArrayList<JSONObject> history = new ArrayList<>();
    private LinearLayout root, messages, settingsPanel;
    private ScrollView scroll;
    private EditText baseInput, keyInput, modelInput, messageInput;
    private TextView status, engineLabel;
    private Button micButton, sendButton, saveSettingsButton;
    private CheckBox saveSettingsCheck;
    private SharedPreferences prefs;
    private static final String PREFS = "atlas_private_settings";
    private static final String KEY_ALIAS = "AtlasBigMoeApiKey";
    private static final String SHERPA_ENGINE = "org.woheller69.ttsengine";
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false, listening = false, busy = false;

    private int dp(float v) { return (int)(v * getResources().getDisplayMetrics().density + .5f); }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(Color.rgb(16,19,24));
        getWindow().setNavigationBarColor(Color.rgb(16,19,24));
        if (Build.VERSION.SDK_INT >= 29) getWindow().setNavigationBarContrastEnforced(false);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        buildUi();
        applySafeInsets();
        if (saved != null) restoreInstanceState(saved);
        else {
            loadSavedSettings();
            addMessage("Atlas is ready. Connect to BigMoe, then tap the microphone or type a message.", false);
            setStatus("Local voice client · Configure BigMoe below");
        }
        // Select SherpaTTS explicitly instead of Android's default (often Google TTS).
        // Do not call setLanguage() here: SherpaTTS should retain the voice/model
        // the user selected in the SherpaTTS app.
        tts = new TextToSpeech(this, result -> {
            ttsReady = result == TextToSpeech.SUCCESS;
            runOnUiThread(() -> {
                if (ttsReady) {
                    engineLabel.setText("Speech engine: SherpaTTS");
                } else {
                    engineLabel.setText("Speech engine: SherpaTTS unavailable — check that it is installed and enabled");
                }
            });
        }, SHERPA_ENGINE);
    }

    private void applySafeInsets() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                int bottom = Math.max(bars.bottom, ime.bottom);
                v.setPadding(bars.left, bars.top, bars.right, bottom);
                return insets;
            });
        } else {
            root.setFitsSystemWindows(true);
        }
        root.requestApplyInsets();
    }

    private TextView text(String value, int size, int color) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(color); return v;
    }
    private GradientDrawableBox bg(int color, int radius) {
        return new GradientDrawableBox(color, dp(radius));
    }
    private static class GradientDrawableBox extends android.graphics.drawable.GradientDrawable {
        GradientDrawableBox(int color, int radius) { setColor(color); setCornerRadius(radius); }
    }
    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL); return l;
    }
    private void pad(View v, int all) { v.setPadding(dp(all),dp(all),dp(all),dp(all)); }
    private Button button(String label) {
        Button b = new Button(this); b.setText(label); b.setAllCaps(false); return b;
    }

    private void buildUi() {
        root = column(); root.setBackgroundColor(Color.rgb(16,19,24));
        setContentView(root);

        LinearLayout header = row(); header.setBackgroundColor(Color.rgb(20,25,32)); pad(header,14);
        LinearLayout titleCol = column();
        TextView title = text("BigMoe Voice",20,Color.WHITE); title.setTypeface(null,1);
        titleCol.addView(title); titleCol.addView(text("BigMoe running locally on this phone",12,0xFF9AA7B7));
        header.addView(titleCol,new LinearLayout.LayoutParams(0,-2,1));
        Button settingsToggle = button("⚙ Settings");
        header.addView(settingsToggle);
        root.addView(header);
        settingsPanel = column(); settingsPanel.setBackgroundColor(Color.rgb(25,30,38)); pad(settingsPanel,12);
        root.addView(settingsPanel);
        addField(settingsPanel,"Server base URL","http://127.0.0.1:8765/v1",false);
        baseInput = (EditText) settingsPanel.getChildAt(settingsPanel.getChildCount()-1);
        addField(settingsPanel,"BigMoe API key","Paste persistent key from BigMoe → Settings → Serve on the network",true);
        keyInput = (EditText) settingsPanel.getChildAt(settingsPanel.getChildCount()-1);
        addField(settingsPanel,"Model ID (optional)","Leave blank to use server default",false);
        modelInput = (EditText) settingsPanel.getChildAt(settingsPanel.getChildCount()-1);
        TextView note = text("In BigMoe, turn ON Settings → Serve on the network and copy its persistent API key. This app still connects to 127.0.0.1; no other device is involved.",12,0xFFB8C3D1);
        note.setPadding(0,dp(5),0,dp(8)); settingsPanel.addView(note);

        // This control must exist before onCreate() loads or restores settings.
        saveSettingsCheck = new CheckBox(this);
        saveSettingsCheck.setText("Save connection details on this phone");
        saveSettingsCheck.setTextColor(Color.WHITE);
        saveSettingsCheck.setButtonTintList(android.content.res.ColorStateList.valueOf(0xFF8FB9E8));
        settingsPanel.addView(saveSettingsCheck);

        LinearLayout actions = row();
        Button test = button("Test connection"); Button hide = button("Hide settings");
        saveSettingsButton = button("Save settings");
        actions.addView(test,new LinearLayout.LayoutParams(0,-2,1));
        actions.addView(saveSettingsButton,new LinearLayout.LayoutParams(0,-2,1));
        actions.addView(hide,new LinearLayout.LayoutParams(0,-2,1));
        settingsPanel.addView(actions);
        saveSettingsButton.setOnClickListener(v -> saveSettings());
        settingsToggle.setOnClickListener(v -> settingsPanel.setVisibility(settingsPanel.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
        hide.setOnClickListener(v -> settingsPanel.setVisibility(View.GONE));
        test.setOnClickListener(v -> testConnection());

        engineLabel = text("Speech engine: connecting to SherpaTTS…",11,0xFF9AA7B7);
        engineLabel.setPadding(dp(12),dp(5),dp(12),dp(5)); root.addView(engineLabel);

        scroll = new ScrollView(this); scroll.setFillViewport(true);
        messages = column(); pad(messages,12); scroll.addView(messages);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));

        status = text("Ready",12,0xFF9AA7B7); status.setPadding(dp(12),dp(4),dp(12),dp(4)); root.addView(status);
        LinearLayout composer = row(); composer.setBackgroundColor(Color.rgb(20,25,32)); pad(composer,8);
        messageInput = new EditText(this); messageInput.setSingleLine(false); messageInput.setMinLines(1); messageInput.setMaxLines(4);
        messageInput.setHint("Talk to Atlas…"); messageInput.setTextColor(Color.WHITE); messageInput.setHintTextColor(0xFF8995A5);
        messageInput.setBackground(bg(Color.rgb(15,20,27),12)); messageInput.setPadding(dp(12),dp(10),dp(12),dp(10));
        messageInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        composer.addView(messageInput,new LinearLayout.LayoutParams(0,-2,1));
        micButton=button("🎙"); composer.addView(micButton);
        sendButton=button("Send"); composer.addView(sendButton);
        root.addView(composer);
        sendButton.setOnClickListener(v -> sendTyped());
        micButton.setOnClickListener(v -> { if(listening) stopListening(); else startListening(); });
        messageInput.setOnEditorActionListener((v,action,event)->{sendTyped();return true;});
    }

    private void addField(LinearLayout parent, String label, String hint, boolean secret) {
        TextView l=text(label,12,0xFFB8C3D1); parent.addView(l);
        EditText e=new EditText(this); e.setSingleLine(true); e.setTextColor(Color.WHITE); e.setHintTextColor(0xFF8995A5);
        e.setHint(hint); e.setTextSize(14); e.setPadding(dp(10),dp(8),dp(10),dp(8)); e.setBackground(bg(Color.rgb(15,20,27),9));
        if(secret)e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(4); p.bottomMargin=dp(8); parent.addView(e,p);
    }


    private void loadSavedSettings() {
        boolean enabled = prefs.getBoolean("save_enabled", false);
        saveSettingsCheck.setChecked(enabled);
        if (!enabled) return;
        baseInput.setText(prefs.getString("base_url", "http://127.0.0.1:8765/v1"));
        modelInput.setText(prefs.getString("model_id", ""));
        try {
            String encrypted = prefs.getString("api_key_enc", "");
            if (!encrypted.isEmpty()) keyInput.setText(decryptSecret(encrypted));
            setStatus("Saved connection settings loaded");
        } catch (Exception e) {
            setStatus("Could not unlock saved API key. Please enter it again.");
        }
    }

    private void saveSettings() {
        if (!saveSettingsCheck.isChecked()) {
            prefs.edit().clear().apply();
            setStatus("Saved login information disabled; stored connection details cleared.");
            return;
        }
        try {
            String encryptedKey = encryptSecret(keyInput.getText().toString().trim());
            prefs.edit()
                .putBoolean("save_enabled", true)
                .putString("base_url", base())
                .putString("model_id", modelInput.getText().toString().trim())
                .putString("api_key_enc", encryptedKey)
                .apply();
            setStatus("Connection settings saved securely on this phone.");
        } catch (Exception e) {
            setStatus("Could not save API key: " + e.getMessage());
        }
    }

    private SecretKey getOrCreateSecretKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return ((KeyStore.SecretKeyEntry) ks.getEntry(KEY_ALIAS, null)).getSecretKey();
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build());
        return generator.generateKey();
    }

    private String encryptSecret(String value) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey());
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        return Base64.encodeToString(combined, Base64.NO_WRAP);
    }

    private String decryptSecret(String value) throws Exception {
        byte[] combined = Base64.decode(value, Base64.NO_WRAP);
        byte[] iv = new byte[12];
        System.arraycopy(combined, 0, iv, 0, iv.length);
        byte[] encrypted = new byte[combined.length - iv.length];
        System.arraycopy(combined, iv.length, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }

    private void restoreInstanceState(Bundle state) {
        baseInput.setText(state.getString("base_url", "http://127.0.0.1:8765/v1"));
        keyInput.setText(state.getString("api_key", ""));
        modelInput.setText(state.getString("model_id", ""));
        messageInput.setText(state.getString("draft", ""));
        settingsPanel.setVisibility(state.getInt("settings_visibility", View.VISIBLE));
        saveSettingsCheck.setChecked(state.getBoolean("save_enabled", false));
        String serialized = state.getString("history", "[]");
        try {
            JSONArray arr = new JSONArray(serialized);
            history.clear();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.getJSONObject(i);
                history.add(item);
                String role = item.optString("role", "");
                String content = item.optString("content", "");
                if ("user".equals(role)) addMessage(content, true);
                else if ("assistant".equals(role)) addMessage(content, false);
            }
        } catch (Exception ignored) {}
        setStatus("Restored after screen rotation");
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("base_url", baseInput.getText().toString());
        out.putString("api_key", keyInput.getText().toString());
        out.putString("model_id", modelInput.getText().toString());
        out.putString("draft", messageInput.getText().toString());
        out.putInt("settings_visibility", settingsPanel.getVisibility());
        out.putBoolean("save_enabled", saveSettingsCheck.isChecked());
        JSONArray arr = new JSONArray();
        for (JSONObject item : history) arr.put(item);
        out.putString("history", arr.toString());
        super.onSaveInstanceState(out);
    }

    private String base() {
        String b=baseInput.getText().toString().trim();
        if(b.isEmpty()) b="http://127.0.0.1:8765/v1";
        while(b.endsWith("/")) b=b.substring(0,b.length()-1);
        return b;
    }
    private HttpURLConnection open(String baseUrl, String apiKey, String path, String method) throws Exception {
        URL url=new URL(baseUrl+path);
        HttpURLConnection c=(HttpURLConnection)url.openConnection();
        c.setRequestMethod(method); c.setConnectTimeout(10000); c.setReadTimeout(120000);
        c.setRequestProperty("Accept","application/json");
        if(!apiKey.isEmpty()) c.setRequestProperty("Authorization","Bearer "+apiKey);
        return c;
    }
    private String read(HttpURLConnection c) throws Exception {
        InputStream in=(c.getResponseCode()<400)?c.getInputStream():c.getErrorStream();
        if(in==null)return "";
        ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] buf=new byte[8192]; int n;
        while((n=in.read(buf))!=-1)out.write(buf,0,n);
        return out.toString("UTF-8");
    }
    private void testConnection() {
        final String baseUrl=base();
        final String apiKey=keyInput.getText().toString().trim();
        setStatus("Testing BigMoe…");
        io.execute(()->{
            try {
                HttpURLConnection c=open(baseUrl,apiKey,"/models","GET");
                int code=c.getResponseCode(); String body=read(c); c.disconnect();
                if(code<200||code>=300) throw new Exception("HTTP "+code+": "+body);
                JSONObject json=new JSONObject(body); JSONArray data=json.optJSONArray("data");
                String detail="BigMoe connected";
                String discoveredModel=null;
                if(data!=null && data.length()>0) {
                    ArrayList<String> ids=new ArrayList<>();
                    for(int i=0;i<data.length();i++) ids.add(data.getJSONObject(i).optString("id"));
                    detail+=" · "+android.text.TextUtils.join(", ",ids);
                    if(ids.size()==1) discoveredModel=ids.get(0);
                }
                String finalDetail=detail;
                String finalModel=discoveredModel;
                runOnUiThread(()->{
                    if(finalModel!=null && modelInput.getText().toString().trim().isEmpty()) modelInput.setText(finalModel);
                    setStatus(finalDetail);settingsPanel.setVisibility(View.GONE);
                });
            } catch(Exception e) { runOnUiThread(()->setStatus("Connection failed: "+e.getMessage())); }
        });
    }

    private void sendTyped() {
        String s=messageInput.getText().toString().trim(); if(s.isEmpty())return;
        messageInput.setText(""); sendMessage(s);
    }
    private JSONObject message(String role,String content) throws Exception {
        JSONObject o=new JSONObject();o.put("role",role);o.put("content",content);return o;
    }
    private void sendMessage(String prompt) {
        if(busy)return;
        final String baseUrl=base();
        final String apiKey=keyInput.getText().toString().trim();
        final String selectedModel=modelInput.getText().toString().trim();
        busy=true; setBusy(true); addMessage(prompt,true); setStatus("BigMoe is thinking…");
        try { history.add(message("user",prompt)); } catch(Exception ignored) {}
        while(history.size()>30)history.remove(0);
        io.execute(()->{
            try {
                JSONObject req=new JSONObject(); JSONArray msgs=new JSONArray();
                // Atlas voice personality; the user's local model remains in control of the answer.
                msgs.put(message("system","You are Atlas, a calm, warm, direct and thoughtful voice assistant. Speak naturally and conversationally. Keep spoken replies clear and reasonably concise. Do not announce that you are an AI unless relevant."));
                for(JSONObject m:history)msgs.put(m);
                req.put("messages",msgs); req.put("stream",false); req.put("temperature",0.7);
                if(!selectedModel.isEmpty())req.put("model",selectedModel);
                HttpURLConnection c=open(baseUrl,apiKey,"/chat/completions","POST"); c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                try(OutputStream os=c.getOutputStream()){os.write(req.toString().getBytes(StandardCharsets.UTF_8));}
                int code=c.getResponseCode();String body=read(c);c.disconnect();
                if(code<200||code>=300)throw new Exception("HTTP "+code+": "+body);
                JSONObject result=new JSONObject(body);
                String reply=result.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content","").trim();
                if(reply.isEmpty())throw new Exception("BigMoe returned an empty response.");
                history.add(message("assistant",reply));
                runOnUiThread(()->{addMessage(reply,false);speak(reply);setStatus("Ready");finishBusy();});
            } catch(Exception e) {
                if(!history.isEmpty() && "user".equals(history.get(history.size()-1).optString("role")))history.remove(history.size()-1);
                runOnUiThread(()->{addMessage("Connection error: "+e.getMessage(),false);setStatus("Request failed");finishBusy();});
            }
        });
    }
    private void setBusy(boolean value){sendButton.setEnabled(!value);micButton.setEnabled(!value);}
    private void finishBusy(){busy=false;setBusy(false);}
    private void addMessage(String value, boolean user) {
        TextView bubble=text(value,15,Color.WHITE);pad(bubble,12);
        bubble.setBackground(bg(user?Color.rgb(36,95,157):Color.rgb(32,39,51),16));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);
        p.gravity=user?Gravity.RIGHT:Gravity.LEFT;p.bottomMargin=dp(9);p.leftMargin=dp(24);p.rightMargin=dp(24);
        messages.addView(bubble,p);scroll.post(()->scroll.fullScroll(View.FOCUS_DOWN));
    }
    private void setStatus(String s){status.setText(s);}

    private void speak(String s) {
        if(ttsReady) {
            tts.stop();
            tts.speak(s,TextToSpeech.QUEUE_FLUSH,null,"atlas-"+System.currentTimeMillis());
        }
    }
    private void startListening() {
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},REQ_AUDIO);return;
        }
        if(!SpeechRecognizer.isRecognitionAvailable(this)){setStatus("No Android speech recognition service is available.");return;}
        try {
            if(recognizer!=null)recognizer.destroy();
            recognizer=SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener(){
                @Override public void onReadyForSpeech(Bundle p){listening=true;micButton.setText("■");setStatus("Listening…");}
                @Override public void onBeginningOfSpeech(){}
                @Override public void onRmsChanged(float r){}
                @Override public void onBufferReceived(byte[] b){}
                @Override public void onEndOfSpeech(){listening=false;micButton.setText("🎙");setStatus("Processing speech…");}
                @Override public void onError(int e){listening=false;micButton.setText("🎙");setStatus("Speech recognition error: "+e);}
                @Override public void onResults(Bundle b){ArrayList<String> r=b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);if(r!=null&&!r.isEmpty())sendMessage(r.get(0));}
                @Override public void onPartialResults(Bundle b){}
                @Override public void onEvent(int e,Bundle b){}
            });
            Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE,Locale.US.toLanguageTag());
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,false);
            recognizer.startListening(i);
        } catch(Exception e){setStatus("Could not start microphone: "+e.getMessage());}
    }
    private void stopListening(){
        listening=false;micButton.setText("🎙");
        if(recognizer!=null){recognizer.stopListening();recognizer.cancel();}
        setStatus("Stopped listening");
    }
    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results){
        super.onRequestPermissionsResult(requestCode,permissions,results);
        if(requestCode==REQ_AUDIO && results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED)startListening();
        else setStatus("Microphone permission is required for voice input.");
    }
    @Override protected void onDestroy(){
        if(recognizer!=null)recognizer.destroy();
        if(tts!=null){tts.stop();tts.shutdown();}
        io.shutdownNow();super.onDestroy();
    }
}
