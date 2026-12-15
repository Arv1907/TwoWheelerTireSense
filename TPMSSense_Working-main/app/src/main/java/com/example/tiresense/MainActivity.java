package com.example.tiresense;

import android.Manifest;
import android.app.*;
import android.os.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import java.util.*;

/** TireSense: responsive dashboard, BLE discovery, editable wheel assignments. */
public class MainActivity extends Activity implements TpmsAdvertisementReceiver.Listener {
 private static final int WHITE=0xffffffff, BLACK=0xff202020, ORANGE=0xffff4a18, GREEN=0xff16865b, AMBER=0xffc18420, RED=0xffc0393c, GRAY=0xff72767a;
 private final String[] names={"FL","FR","RL","RR"},ids={"","","",""};
 private final float[] pressure={Float.NaN,Float.NaN,Float.NaN,Float.NaN},temperature=new float[4],acceleration=new float[4];
 private final long[] lastSeen=new long[4];
 private final TextView[] badges=new TextView[4];
 private final LinkedHashMap<String,Seen> discovered=new LinkedHashMap<>();
 private final Handler ui=new Handler(Looper.getMainLooper());
 private final ArrayDeque<String> log=new ArrayDeque<>();
 private TpmsAdvertisementReceiver receiver;
 private BluetoothLeScanner scanner;
 private boolean scanning;
 private int tab=0,selected=0;
 private float low=29,high=38,target=33;
 private LinearLayout page;
 private TextView logView,healthView,statusView;
 private Typeface regular,bold;
 private ScrollView contentScroll;
 private FrameLayout carCanvas;
 private final ArrayList<Spinner> sensorPickers=new ArrayList<>();
 private final ArrayList<ArrayAdapter<String>> sensorAdapters=new ArrayList<>();
 private final ArrayList<ArrayList<String>> sensorChoices=new ArrayList<>();
 private boolean updatingChoices;
 // Bounded, rate-limited discovery; MAC matching is NOT cryptographic authentication.
 private static final int MAX_DISCOVERED=32;
 private static final long DISCOVERY_TTL_MS=300000L, UI_THROTTLE_MS=1000L;
 private final HashMap<String,Long> lastLogged=new HashMap<>();
 private long lastChoicesRefresh=0;
 private static boolean validMac(String mac){return mac!=null&&mac.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}");}
 private static boolean validReading(float psi,float c,float g){
  // Conservative sanity bounds, not sensor-specific physical limits.
  return Float.isFinite(psi)&&Float.isFinite(c)&&Float.isFinite(g)
   &&psi>=0f&&psi<=150f&&c>=-40f&&c<=125f&&Math.abs(g)<=2000f;
 }

 private static class Seen {int rssi;long time;Seen(int r,long t){rssi=r;time=t;}}
 private int dp(float x){return Math.round(x*getResources().getDisplayMetrics().density);}
 private int availableWidth(){return Math.max(dp(240),getResources().getDisplayMetrics().widthPixels);}
 private GradientDrawable bg(int color){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(12));return d;}
 private LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(1);return l;}
 private TextView text(String s,int size,boolean strong){TextView t=new TextView(this);t.setText(s);t.setTextColor(BLACK);t.setTextSize(size);t.setTypeface(strong?bold:regular);return t;}
 private void add(LinearLayout parent,View v){parent.addView(v,new LinearLayout.LayoutParams(-1,-2));}
 private TextView button(String title,Runnable action){TextView t=text(title,14,true);t.setTextColor(WHITE);t.setGravity(Gravity.CENTER);t.setPadding(dp(10),dp(12),dp(10),dp(12));t.setBackground(bg(ORANGE));t.setOnClickListener(v->action.run());return t;}
 private void heading(String title){TextView t=text(title,19,true);t.setPadding(0,dp(12),0,dp(8));add(page,t);}
 private final Runnable refresh=new Runnable(){public void run(){if(tab==0)updateDashboard(false);ui.postDelayed(this,1000);}};
 private final ScanCallback callback=new ScanCallback(){
  @Override public void onScanResult(int type,ScanResult result){
   ScanRecord record=result.getScanRecord();if(record==null)return;
   byte[] data=record.getManufacturerSpecificData(0x004B);
   // Discovery candidates must at least have a complete TPMS_DATA frame.
   // CRC verification and wheel matching remain in TpmsAdvertisementReceiver.
   if(data==null||data.length!=9||(data[0]&0xff)!=0x41)return;
   if(result.getDevice()==null)return;
   String mac=result.getDevice().getAddress().toUpperCase(Locale.US);
   if(!validMac(mac))return;
   int rssi=result.getRssi();
   ui.post(()->{long now=System.currentTimeMillis();
    discovered.put(mac,new Seen(rssi,now));
    Iterator<Map.Entry<String,Seen>> it=discovered.entrySet().iterator();
    while(it.hasNext())if(now-it.next().getValue().time>DISCOVERY_TTL_MS)it.remove();
    while(discovered.size()>MAX_DISCOVERED){String oldest=null;long oldestTime=Long.MAX_VALUE;
     for(Map.Entry<String,Seen> entry:discovered.entrySet())if(entry.getValue().time<oldestTime){oldest=entry.getKey();oldestTime=entry.getValue().time;}
     if(oldest==null)break;discovered.remove(oldest);lastLogged.remove(oldest);
    }
    Long previous=lastLogged.get(mac);
    if(previous==null||now-previous>=UI_THROTTLE_MS){
     lastLogged.put(mac,now);
     if(tab==2){StringBuilder hex=new StringBuilder();for(byte b:data)hex.append(String.format(Locale.US,"%02X ",b&255));
      appendLog(mac+" RSSI "+rssi+" 0x004B: "+hex);}
    }
    if(tab==3&&now-lastChoicesRefresh>=UI_THROTTLE_MS){lastChoicesRefresh=now;refreshSensorChoices();}
   });
   receiver.process(result);
  }
  @Override public void onScanFailed(int error){ui.post(()->{scanning=false;Toast.makeText(MainActivity.this,"BLE scan error "+error,Toast.LENGTH_LONG).show();updateStatus();});}
 };
 @Override public void onCreate(Bundle state){super.onCreate(state);
  try{regular=Typeface.createFromAsset(getAssets(),"fonts/aumovio_office_regular.ttf");bold=Typeface.createFromAsset(getAssets(),"fonts/aumovio_office_bold.ttf");}
  catch(Exception e){regular=Typeface.DEFAULT;bold=Typeface.DEFAULT_BOLD;}
  receiver=new TpmsAdvertisementReceiver(this);
  android.content.SharedPreferences prefs=getSharedPreferences("tpms",0);
  low=prefs.getFloat("low",29);high=prefs.getFloat("high",38);target=prefs.getFloat("target",33);
  for(int i=0;i<4;i++){ids[i]=prefs.getString("mac"+i,"");receiver.setId(i,ids[i]);}
  if(state!=null){tab=state.getInt("tab",0);selected=state.getInt("wheel",0);}
  render();ui.post(this::startScan);ui.postDelayed(refresh,1000);
 }
 @Override protected void onSaveInstanceState(Bundle b){b.putInt("tab",tab);b.putInt("wheel",selected);super.onSaveInstanceState(b);}
 @Override public void onReading(int wheel,float psi,float c,float g,String mac){ui.post(()->{
  if(wheel<0||wheel>3||!validMac(mac)||!validReading(psi,c,g))return;
  // Do not trust the callback's wheel index alone: require current assignment.
  if(ids[wheel].isEmpty()||!mac.equalsIgnoreCase(ids[wheel]))return;
  pressure[wheel]=psi;temperature[wheel]=c;acceleration[wheel]=g;lastSeen[wheel]=System.currentTimeMillis();
  if(tab==2)appendLog(String.format(Locale.US,"%s %s %.1f PSI %.1f C %.2f g (receiver accepted)",mac,names[wheel],psi,c,g));
  if(tab==0)updateDashboard(true);
 });}
 @Override public void onDiagnostic(String mac,String info){ui.post(()->{if(tab==2&&log.size()<25)appendLog(mac+" "+(info==null?"":info.substring(0,Math.min(160,info.length()))));});}
 private void appendLog(String s){log.addFirst(s);while(log.size()>25)log.removeLast();if(tab==2&&logView!=null){StringBuilder b=new StringBuilder();for(String line:log)b.append(line).append("\n\n");logView.setText(b.toString());}}
 private boolean fresh(int i){return !Float.isNaN(pressure[i])&&System.currentTimeMillis()-lastSeen[i]<30000;}
 private String psi(int i){return fresh(i)?String.format(Locale.US,"%.1f",pressure[i]):"--";}
 private String temp(int i){return fresh(i)?String.format(Locale.US,"%.0f",temperature[i]):"--";}
 private String accel(int i){return fresh(i)?String.format(Locale.US,"%.2f",acceleration[i]):"--";}
 private int color(int i){if(!fresh(i))return GRAY;if(pressure[i]<low||pressure[i]>high)return RED;if(pressure[i]<low+2||pressure[i]>high-2)return AMBER;return GREEN;}
 private String tireStatus(int i){int c=color(i);return c==GRAY?"NO DATA":c==RED?"CRITICAL":c==AMBER?"WARNING":"NORMAL";}
 private String bleStatus(){if(Build.VERSION.SDK_INT>=31&&checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED)return "BLE permission";
  BluetoothManager m=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);BluetoothAdapter a=m==null?null:m.getAdapter();if(a==null||!a.isEnabled())return "BLE OFF";
  for(int i=0;i<4;i++)if(fresh(i))return "SENSOR ACTIVE";return scanning?"BLE ON":"BLE READY";
 }
 private void render(){Arrays.fill(badges,null);sensorPickers.clear();sensorAdapters.clear();sensorChoices.clear();
  LinearLayout root=col();root.setBackgroundColor(WHITE);setContentView(root);
  // Header is two rows: branding/menu and compact BLE status. No fixed-width competition.
  LinearLayout header=col();header.setPadding(dp(10),dp(5),dp(10),dp(3));add(root,header);
  LinearLayout bar=new LinearLayout(this);bar.setGravity(Gravity.CENTER_VERTICAL);add(header,bar);
  ImageButton menu=new ImageButton(this);menu.setImageResource(R.drawable.ic_menu);menu.setBackgroundColor(0x00000000);menu.setContentDescription("Open navigation menu");bar.addView(menu,new LinearLayout.LayoutParams(dp(48),dp(48)));
  menu.setOnClickListener(v->{
     PopupMenu pop=new PopupMenu(this,menu);
     String[] titles={"Dashboard","Tire Filling Assistant","BLE Data","Settings","Minimize","Exit"};
     for(int i=0;i<titles.length;i++)pop.getMenu().add(0,i,i,titles[i]);
     pop.setOnMenuItemClickListener(item->{
      int action=item.getItemId();
      if(action==4){moveTaskToBack(true);return true;}
      if(action==5){new AlertDialog.Builder(this).setTitle("Exit TireSense?")
       .setMessage("Stop BLE scanning and close the app?")
       .setNegativeButton("Cancel",null)
       .setPositiveButton("Exit",(dialog,which)->{stopScan();finishAffinity();}).show();return true;}
      tab=action;render();return true;
     });pop.show();
    });
  ImageView logo=new ImageView(this);logo.setImageResource(R.drawable.aumovio_logo);logo.setScaleType(ImageView.ScaleType.FIT_START);logo.setAdjustViewBounds(true);bar.addView(logo,new LinearLayout.LayoutParams(0,dp(44),1));
  TextView appTitle=text("TireSense",17,true);appTitle.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);bar.addView(appTitle,new LinearLayout.LayoutParams(-2,dp(44)));
  LinearLayout statusRow=new LinearLayout(this);statusRow.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);add(header,statusRow);
  ImageView bt=new ImageView(this);bt.setImageResource(R.drawable.ic_bluetooth);statusRow.addView(bt,new LinearLayout.LayoutParams(dp(18),dp(22)));
  statusView=text("",11,true);statusView.setMaxLines(1);statusView.setPadding(dp(4),0,dp(4),0);statusRow.addView(statusView);updateStatus();
  View.OnClickListener statusHelp=v->new AlertDialog.Builder(this).setTitle("Bluetooth status").setMessage("SENSOR ACTIVE: Valid sensor data in 30 seconds.\nBLE ON: Scanning.\nBLE READY: Bluetooth on, not scanning.\nBLE OFF: Bluetooth disabled.\nBLE permission: Permission required.\n\nNo pairing or connection is required.").setPositiveButton("OK",null).show();bt.setOnClickListener(statusHelp);statusView.setOnClickListener(statusHelp);
  contentScroll=new ScrollView(this);contentScroll.setFillViewport(true);root.addView(contentScroll,new LinearLayout.LayoutParams(-1,0,1));page=col();page.setPadding(dp(12),dp(6),dp(12),dp(12));contentScroll.addView(page,new ScrollView.LayoutParams(-1,-2));logView=null;healthView=null;carCanvas=null;
  if(tab==0)dashboard();else if(tab==1)fill();else if(tab==2)bleData();else settings();
  TextView footer=text("© 2026 AUMOVIO | TireSense",11,false);footer.setTextColor(ORANGE);footer.setGravity(Gravity.CENTER);footer.setPadding(0,dp(6),0,dp(12));add(root,footer);
 }
 private void updateStatus(){if(statusView==null)return;String s=bleStatus();statusView.setText(s);statusView.setTextColor(s.equals("SENSOR ACTIVE")?GREEN:s.equals("BLE OFF")?RED:s.equals("BLE permission")?GRAY:ORANGE);}
 private void updateDashboard(boolean animate){if(tab!=0)return;int missing=0,warn=0,critical=0;
  for(int i=0;i<4;i++){int c=color(i);if(c==GRAY)missing++;else if(c==RED)critical++;else if(c==AMBER)warn++;
   TextView b=badges[i];if(b==null)continue;String value=names[i]+"\n"+psi(i)+" PSI\n"+temp(i)+"°C\n"+tireStatus(i);
   boolean changed=!value.contentEquals(b.getText())||!Integer.valueOf(c).equals(b.getTag());if(!changed)continue;
   b.setText(value);b.setTag(c);b.setBackground(bg(c));if(animate){b.animate().cancel();b.setAlpha(.6f);b.setScaleX(1.05f);b.setScaleY(1.05f);b.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(400).start();}
  }
  if(healthView!=null){String summary=critical>0?critical+" CRITICAL TIRE ALERT(S)":warn>0?warn+" TIRE WARNING(S)":missing>0?missing+" SENSOR(S) UNAVAILABLE":"ALL TIRES NORMAL";healthView.setText(summary);healthView.setBackground(bg(critical>0?RED:warn>0?AMBER:missing>0?GRAY:GREEN));}
  updateStatus();
 }
 private void dashboard(){healthView=text("",14,true);healthView.setGravity(Gravity.CENTER);healthView.setTextColor(WHITE);healthView.setPadding(dp(8),dp(11),dp(8),dp(11));add(page,healthView);
  // Measure the real content width and height after layout, not display pixel dimensions.
  carCanvas=new FrameLayout(this);LinearLayout.LayoutParams wrap=new LinearLayout.LayoutParams(-1,-2);wrap.topMargin=dp(10);page.addView(carCanvas,wrap);
  carCanvas.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,oright,ob)->{
   int w=r-l;if(w<=0)return;int desiredHeight=calculateCarHeight(w);
   if(carCanvas.getLayoutParams().height!=desiredHeight){carCanvas.getLayoutParams().height=desiredHeight;carCanvas.requestLayout();}
  });
  ImageView photo=new ImageView(this);photo.setImageResource(R.drawable.car_top);photo.setScaleType(ImageView.ScaleType.FIT_CENTER);
  FrameLayout.LayoutParams photoParams=new FrameLayout.LayoutParams(-1,-1);photoParams.gravity=Gravity.CENTER;carCanvas.addView(photo,photoParams);
  // Four overlays use relative positioning inside the measured car canvas.
  for(int i=0;i<4;i++){final int wheel=i;TextView badge=text("",11,true);badge.setTextColor(WHITE);badge.setGravity(Gravity.CENTER);badge.setPadding(dp(2),dp(3),dp(2),dp(3));badge.setMaxLines(4);
   FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(dp(80),dp(78));p.gravity=(i%2==0?Gravity.LEFT:Gravity.RIGHT)|(i<2?Gravity.TOP:Gravity.BOTTOM);carCanvas.addView(badge,p);badges[i]=badge;
   badge.setOnClickListener(v->{selected=wheel;new AlertDialog.Builder(this).setTitle(names[wheel]+" TPMS sensor").setMessage("Pressure: "+psi(wheel)+" PSI\nTemperature: "+temp(wheel)+" °C\nAcceleration: "+accel(wheel)+" g\nStatus: "+tireStatus(wheel)).setPositiveButton("Fill assistant",(d,x)->{tab=1;render();}).setNegativeButton("Close",null).show();});
  }
  carCanvas.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,oright,ob)->placeBadges(r-l,b-t));
  updateDashboard(false);
 }
 private int calculateCarHeight(int contentWidth){
  int screenHeight=getResources().getDisplayMetrics().heightPixels;
  boolean landscape=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
  int limit=landscape?Math.max(dp(240),screenHeight-dp(150)):Math.max(dp(330),screenHeight-dp(205));
  return Math.min(Math.round(contentWidth*1.42f),limit);
 }
 private void placeBadges(int w,int h){if(w<=0||h<=0)return;
  // Keep all four indicators fully inside the available width, including compact phones.
  int badgeWidth=Math.max(dp(56),Math.min(dp(86),Math.round(w*.24f)));
  int badgeHeight=Math.max(dp(62),Math.min(dp(78),Math.round(h*.17f)));
  int margin=Math.max(dp(2),Math.round(w*.015f));
  int vertical=Math.max(dp(6),Math.round(h*.11f));
  for(int i=0;i<4;i++){TextView badge=badges[i];if(badge==null)continue;
   FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)badge.getLayoutParams();
   p.width=badgeWidth;p.height=badgeHeight;p.gravity=(i%2==0?Gravity.LEFT:Gravity.RIGHT)|(i<2?Gravity.TOP:Gravity.BOTTOM);
   p.leftMargin=(i%2==0)?margin:0;p.rightMargin=(i%2==1)?margin:0;
   p.topMargin=(i<2)?vertical:0;p.bottomMargin=(i>=2)?vertical:0;
   badge.setTextSize(w<dp(340)?9:10);badge.setLayoutParams(p);
  }
 }
 private void fill(){heading("TIRE FILLING ASSISTANT");for(int i=0;i<4;i++){final int wheel=i;TextView choice=button(names[i]+"  "+psi(i)+" PSI  |  "+temp(i)+"°C  |  "+accel(i)+" g",()->{selected=wheel;render();});choice.setMaxLines(3);add(page,choice);}
  heading("Target: "+target+" PSI");String msg=!fresh(selected)?"No fresh sensor reading. Use a calibrated gauge.":pressure[selected]<target-.5?String.format(Locale.US,"Add approximately %.1f PSI and recheck.",target-pressure[selected]):pressure[selected]>target+.5?"Above target. Check cold inflation specification.":"Target reached. Verify with a gauge.";add(page,text(msg,16,false));
 }
 private void bleData(){heading("RECEIVED BLE ADVERTISING DATA");add(page,text("Device ID (48-bit MAC) | Manufacturer 0x004B | Frame 0x41",13,false));add(page,button("Clear received data",()->{log.clear();if(logView!=null)logView.setText("");}));logView=text("",12,false);logView.setTextIsSelectable(true);add(page,logView);for(String line:log)logView.append(line+"\n\n");}
 private LinearLayout card(String title,String subtitle,int iconId){LinearLayout c=col();c.setPadding(dp(12),dp(14),dp(12),dp(16));GradientDrawable d=bg(0xfff6f7f8);d.setStroke(dp(1),0xffe4e6e8);c.setBackground(d);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(14);page.addView(c,p);
  LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);ImageView icon=new ImageView(this);icon.setImageResource(iconId);row.addView(icon,new LinearLayout.LayoutParams(dp(26),dp(26)));TextView label=text(title,17,true);label.setPadding(dp(9),0,0,0);label.setMaxLines(2);row.addView(label,new LinearLayout.LayoutParams(0,-2,1));add(c,row);
  TextView desc=text(subtitle,12,false);desc.setPadding(0,dp(6),0,dp(8));add(c,desc);return c;
 }
 private EditText field(LinearLayout parent,String label,String value,boolean numeric){TextView title=text(label,14,true);title.setPadding(0,dp(10),0,dp(4));add(parent,title);EditText input=new EditText(this);input.setSingleLine(true);input.setText(value);input.setTextColor(BLACK);input.setTypeface(regular);input.setTextSize(16);input.setSelectAllOnFocus(true);input.setInputType(numeric?android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL:android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);GradientDrawable d=bg(WHITE);d.setStroke(dp(1),0xffc9cdd0);input.setBackground(d);input.setPadding(dp(10),dp(10),dp(10),dp(10));input.setMinWidth(0);add(parent,input);return input;}
 private void settings(){heading("Settings");add(page,text("Manage tire pressure limits and assign BLE sensors.",13,false));LinearLayout limits=card("Tire pressure","Cold-pressure target and warning limits in PSI",R.drawable.ic_pressure);
  EditText lo=field(limits,"Low pressure warning",Float.toString(low),true),hi=field(limits,"High pressure warning",Float.toString(high),true),ta=field(limits,"Target inflation pressure",Float.toString(target),true);
  LinearLayout sensors=card("Sensor assignment","Select a detected advertiser or edit its 48-bit MAC address",R.drawable.ic_sensor);
  ImageView preview=new ImageView(this);preview.setImageResource(R.drawable.car_top);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);sensors.addView(preview,new LinearLayout.LayoutParams(-1,dp(105)));
  EditText[] inputs=new EditText[4];String[] full={"Front left (FL)","Front right (FR)","Rear left (RL)","Rear right (RR)"};
  for(int i=0;i<4;i++){
   final int wheel=i;inputs[i]=field(sensors,full[i],ids[i],false);
   Spinner picker=new Spinner(this);picker.setMinimumHeight(dp(48));
   ArrayList<String> choices=new ArrayList<>();choices.add("Select detected sensor for "+names[i]);
   ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,choices);adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);picker.setAdapter(adapter);
   picker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
    public void onNothingSelected(AdapterView<?> parent){}
    public void onItemSelected(AdapterView<?> parent,View view,int position,long id){
     if(updatingChoices||position==0)return;String mac=choices.get(position).substring(0,17);
     for(int j=0;j<4;j++)if(j!=wheel&&mac.equalsIgnoreCase(inputs[j].getText().toString().trim())){Toast.makeText(MainActivity.this,"Already selected for "+names[j],Toast.LENGTH_LONG).show();picker.setSelection(0);return;}
     inputs[wheel].setText(mac);
    }
   });
   add(sensors,picker);sensorPickers.add(picker);sensorAdapters.add(adapter);sensorChoices.add(choices);
  }
  refreshSensorChoices();
  add(sensors,text("Detected MAC addresses update automatically. Manual editing is available for every wheel.",12,false));
  add(page,button("✓  Save settings",()->{
   try{float l=Float.parseFloat(lo.getText().toString().trim()),h=Float.parseFloat(hi.getText().toString().trim()),t=Float.parseFloat(ta.getText().toString().trim());
    if(!Float.isFinite(l)||!Float.isFinite(h)||!Float.isFinite(t)||l<1||l>=t||t>=h||h>100)throw new IllegalArgumentException("Use 1 ≤ low < target < high ≤ 100 PSI");
    TpmsAdvertisementReceiver candidate=new TpmsAdvertisementReceiver(this);String[] next=new String[4];
    HashSet<String> assigned=new HashSet<>();
    for(int i=0;i<4;i++){
     next[i]=inputs[i].getText().toString().trim().toUpperCase(Locale.US);
     if(!next[i].isEmpty()&&!validMac(next[i]))throw new IllegalArgumentException("Invalid MAC for "+names[i]);
     if(!next[i].isEmpty()&&!assigned.add(next[i]))throw new IllegalArgumentException("Duplicate sensor MAC: "+next[i]);
     candidate.setId(i,next[i]);
    }
    android.content.SharedPreferences.Editor e=getSharedPreferences("tpms",0).edit().putFloat("low",l).putFloat("high",h).putFloat("target",t);
    for(int i=0;i<4;i++)e.putString("mac"+i,next[i]);if(!e.commit())throw new IllegalStateException("Could not save settings");
    low=l;high=h;target=t;for(int i=0;i<4;i++){if(!next[i].equals(ids[i])){pressure[i]=Float.NaN;lastSeen[i]=0;}ids[i]=next[i];}receiver=candidate;tab=0;Toast.makeText(this,"Settings saved",Toast.LENGTH_SHORT).show();render();
   }catch(Exception ex){Toast.makeText(this,ex.getMessage(),Toast.LENGTH_LONG).show();}
  }));
 }
 private void refreshSensorChoices(){if(tab!=3||sensorPickers.size()!=4)return;long now=System.currentTimeMillis();updatingChoices=true;
  for(int i=0;i<4;i++){Spinner picker=sensorPickers.get(i);ArrayList<String> choices=sensorChoices.get(i);String previous=picker.getSelectedItemPosition()>0?(String)picker.getSelectedItem():null;
   choices.clear();choices.add("Select detected sensor for "+names[i]);
   for(Map.Entry<String,Seen> entry:discovered.entrySet())if(now-entry.getValue().time<=300000)choices.add(entry.getKey()+" | RSSI "+entry.getValue().rssi+" dBm");
   sensorAdapters.get(i).notifyDataSetChanged();int selectedIndex=previous==null?0:choices.indexOf(previous);picker.setSelection(Math.max(0,selectedIndex),false);
  }updatingChoices=false;
 }
 private void startScan(){if(scanning||isFinishing())return;
  if(Build.VERSION.SDK_INT>=31){if(checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)!=PackageManager.PERMISSION_GRANTED||checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},1);return;}}
  else if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},1);return;}
  BluetoothManager manager=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);BluetoothAdapter adapter=manager==null?null:manager.getAdapter();if(adapter==null||!adapter.isEnabled()){Toast.makeText(this,"Enable Bluetooth to scan",Toast.LENGTH_LONG).show();return;}
  scanner=adapter.getBluetoothLeScanner();if(scanner!=null)try{scanner.startScan(Collections.singletonList(new ScanFilter.Builder().setManufacturerData(0x004B,new byte[0]).build()),new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(),callback);scanning=true;updateStatus();}catch(Exception ex){Toast.makeText(this,"Scan failed: "+ex.getMessage(),Toast.LENGTH_LONG).show();}
 }
 private void stopScan(){if(scanning&&scanner!=null)try{scanner.stopScan(callback);}catch(SecurityException ignored){}catch(IllegalStateException ignored){}scanning=false;}
 @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){super.onRequestPermissionsResult(request,permissions,grants);boolean ok=grants.length>0;for(int g:grants)ok&=g==PackageManager.PERMISSION_GRANTED;if(ok)startScan();else Toast.makeText(this,"Nearby devices permission required",Toast.LENGTH_LONG).show();}
 @Override protected void onDestroy(){stopScan();ui.removeCallbacksAndMessages(null);super.onDestroy();}
}
