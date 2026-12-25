package qa.fynlo.probe;
import android.app.*;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.graphics.*;
import android.view.*;
import android.view.accessibility.*;
import android.os.*;
import android.content.*;
import java.io.*;
import java.util.*;
import java.util.regex.*;
import static android.os.SystemClock.*;

public class Taps extends Instrumentation {
  String APP="app.fynlo.preview.light6", ACT=APP+"/app.fynlo.MainActivity";
  UiAutomation ui;
  File dir;
  PrintWriter log;
  int w,h,round;
  String test;
  boolean slow;
  ArrayList<Node> nodes=new ArrayList<>();
  static class Node{
    String text,desc,clazz;
    Rect box=new Rect();
    AccessibilityNodeInfo obj;
    boolean edit,scroll,enabled,click;
    Node(AccessibilityNodeInfo n){
      obj=n;text=string(n.getText());desc=string(n.getContentDescription()); clazz=string(n.getClassName());
      edit=n.isEditable()||clazz.endsWith(".EditText"); scroll=n.isScrollable();enabled=n.isEnabled();click=n.isClickable();
      n.getBoundsInScreen(box);
    }
    static String string(CharSequence s){return s==null?"":s.toString().trim().replaceAll("\\s+"," ");}
    public String toString(){return (enabled?"":"X")+(edit?"$":"")+(click?"*":"")+(scroll?"^":"")+text+(desc.isEmpty()?"":"["+desc+"]")+"@"+box.centerX()+","+box.centerY();}
  }
  void usePreview(boolean prior){
    APP = prior ? "app.fynlo.preview.light5" : "app.fynlo.preview.light6";
    ACT = APP + "/app.fynlo.MainActivity";
  }
  public void onCreate(Bundle data){
    super.onCreate(data);
    usePreview(data != null && "yes".equals(data.getString("previous")));
    start();
  }
  void say(String s){log.println(s);log.flush();}
  void visit(AccessibilityNodeInfo obj,int depth){
    if(obj==null||depth>55)return;
    Node n=new Node(obj);
    if(obj.isVisibleToUser()&&!n.box.isEmpty()&&n.box.centerY()>0&&n.box.centerY()<h &&(n.click||n.edit||n.scroll||!n.text.isEmpty()||!n.desc.isEmpty()))nodes.add(n);
    for(int i=0;i<obj.getChildCount();i++)visit(obj.getChild(i),depth+1);
  }
  String pkg;
  void read(){
    nodes.clear();
    // A stale Compose accessibility tree can still mention a dismissed sheet.
    try { UiAutomation.class.getMethod("clearCache").invoke(ui); } catch (ReflectiveOperationException unsupported) { }

    AccessibilityNodeInfo root=ui.getRootInActiveWindow();
    pkg=root==null?"":String.valueOf(root.getPackageName());
    visit(root,0);
  }
  void dump(String id){say(id+" "+pkg+" "+nodes);}
  void shell(String cmd)throws Exception{
    try(FileInputStream in=new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd))){byte[] data=new byte[512];while(in.read(data)>0){}}
  }
  void emit(long base,int action,float x,float y){
    MotionEvent e=MotionEvent.obtain(base,uptimeMillis(),action,x,y,0);
    e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
    ui.injectInputEvent(e,true);
    e.recycle();
  }
  void tap(Node n){
    int x=n.box.centerX(),y=n.box.centerY(); long t=uptimeMillis();
    say("tap "+n);
    if(pkg.endsWith(".documentsui")&&(n.text.equals("Demo.csv")||n.text.equals("PreviewProof.txt"))){
      try{
        shell("input tap "+x+" "+y);
        sleep(420);
        if(n.obj.refresh() && n.obj.isVisibleToUser()){
          AccessibilityNodeInfo row=n.obj;
          while(row!=null&&!row.isClickable())row=row.getParent();
          if(row!=null) say("picker row "+row.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        }
        return;
      } catch(Exception failure){say(failure.toString());}
    }
    emit(t,0,x,y);sleep(45);emit(t,1,x,y);
  }
  void swipe(boolean reverse){
    Rect bounds=new Rect(0,h/6,w,h*5/6);
    int big=0;
    for(Node n:nodes)if(n.scroll&&n.box.height()>h/7&&n.box.height()*n.box.width()>big){bounds=n.box;big=bounds.width()*bounds.height();}
    float x=bounds.centerX()+bounds.width()*.135f, span=bounds.height()*.245f*(reverse?-1f:1f);
    float a=bounds.centerY()+span;
    say("swipe "+bounds+" "+reverse);
    long t=uptimeMillis();emit(t,0,x,a);
    for(int i=1;i<=11;i++){sleep(17);emit(t,2,x,a-2*span*i/11);}
    sleep(95);emit(t,1,x,a-2*span);sleep(605);
  }
  Node match(String target){
    int index=0;
    if(target.matches(".*#-?[0-9]+$")){int p=target.lastIndexOf('#');index=Integer.parseInt(target.substring(p+1));target=target.substring(0,p);}
    ArrayList<Node> hits=new ArrayList<>();
    for(String key:target.split("\\|")){
      for(Node n:nodes){
        String t=n.text,d=n.desc;
        if(key.equals("$")?n.edit:key.equals("field")?n.edit&&!n.click:key.equals("checkbox")?n.clazz.endsWith(".CheckBox"):key.equals("*")?n.click:key.startsWith("~")?(t+" "+d).toLowerCase(Locale.ROOT).contains(key.substring(1).toLowerCase(Locale.ROOT)):key.equalsIgnoreCase(t)||key.equalsIgnoreCase(d))hits.add(n);
      }
      int i=index<0?hits.size()+index:index;
      if(i>=0&&i<hits.size())return hits.get(i);hits.clear();
    }
    return null;
  }
  Node find(String q,int tries)throws Exception{
    String prev="";
    for(int k=0;k<=tries;k++){
      for(int j=0;j<(k==0?4:2);j++){
        read();
        Node n=match(q);
        if(n!=null&&n.box.height()>=12)return n;
        if(k==0 && j==1 && match("Wait")!=null&&pkg.equals("android")){tap(match("Wait"));sleep(800);}
        sleep(130);
      }
      if(k==tries||(k>=3&&prev.equals(nodes.toString())))break;
      prev=nodes.toString();dump("seek "+q);swipe(false);
    }
    if(tries==0)return null;
    throw new Exception("control missing "+q);
  }
  void image(Bitmap b,String key,boolean jpg)throws Exception{
    if(b==null)return;
    try(FileOutputStream file=new FileOutputStream(new File(dir,test+"_"+key+(jpg?".jpg":".png")))){
      b.compress(jpg?Bitmap.CompressFormat.JPEG:Bitmap.CompressFormat.PNG,90,file);
    }
  }
  void shot(String key)throws Exception{
    Bitmap b=ui.takeScreenshot();image(b,key,false);if(b!=null)b.recycle();
  }
  void enter(String target,String value)throws Exception{
    Node f=find(target,5);tap(f);sleep(320);
    read();Node focused=null;
    if(f.edit) {
      if(f.obj.refresh()) focused=f;
      if(focused==null)focused=match(target);
    }else for(Node n:nodes)if(n.edit&&n.obj.isFocused())focused=n;
    if(focused==null)focused=f;
    if(focused.edit && !focused.obj.isFocused() && !focused.click){tap(focused);sleep(430);focused.obj.refresh();}
    Bundle a=new Bundle();a.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);
    if(!focused.obj.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,a))throw new Exception("text refused "+target);
    say("input "+value);sleep(590);
    for(AccessibilityWindowInfo window:ui.getWindows())if(window.getType()==AccessibilityWindowInfo.TYPE_INPUT_METHOD){back();break;}
  }
  void back(){sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);sleep(460);}
  void launch(boolean reset)throws Exception{
    read();
    for(int i=0;pkg.endsWith(".documentsui")&&i<4;i++){back();read();}
    if(reset)shell("pm clear "+APP);
    shell("am start -S -W -n "+ACT);
    sleep(750);
    for(int i=0;i<38;i++){read();if((match("Expense")!=null||match("Show balances")!=null)&&pkg.equals(APP)){sleep(350);return;}
      if(match("Wait")!=null&&"android".equals(pkg))tap(match("Wait"));sleep(300);}
    throw new Exception("launch failed");
  }
  static class Sample{
    Bitmap b;int at;
    Sample(Bitmap x,int t){b=x;at=t;}
  }
  void confirm(Node action,String expected)throws Exception{
    dump("FORM");shot("form");
    if(!action.enabled)throw new Exception("disabled "+action);
    if(match("~"+expected)!=null)say("Before label present "+expected);
    if(slow){shell("settings put global animator_duration_scale 2.5");sleep(340);say("Extra slow-motion inspection");}
    tap(action);
    long started=uptimeMillis();
    List<Sample> frames=new ArrayList<>();
    Rect label=null;String observed="";long first=-1;
    while(uptimeMillis()-started< (first<0?3300L:Math.max(1200,first+430))){
      long dt=uptimeMillis()-started;
      Bitmap bmp=ui.takeScreenshot();
      if(bmp!=null&&frames.size()<50)frames.add(new Sample(bmp,(int)dt));
      else if(bmp!=null)bmp.recycle();
      if(label==null && dt>(slow?1450:1140)){
        read();Node n=match("~"+expected);
        if(n!=null && pkg.equals(APP)){
          label=n.box;observed=n.text; first=uptimeMillis()-started;dump("MESSAGE");}
      }
      if(frames.size()>=49 && first>=0 && dt>first+420)break;
      sleep(slow?18:6);
    }
    read();
    if(slow){shell("settings put global animator_duration_scale 1");}
    Node finalText=match("~"+expected);
    if(finalText!=null&&pkg.equals(APP)){label=finalText.box;observed=finalText.text;}
    dump("VISIBLE");
    say("RESULT "+test+" "+(label==null?"UNCONFIRMED":("LABEL "+label.flattenToString()+" "+observed))+" time="+first+" samples="+frames.size());
    if(!frames.isEmpty())image(frames.get(frames.size()-1).b,"during",false);
    int y=label==null?0:Math.max(0,label.centerY()-130),dy=label==null?0:Math.min(h-y,260);
    for(Sample f:frames){
      if(label!=null&&dy>0 && f.at<=first+575){
        int x=Math.max(0,label.left-200);
        Bitmap crop=Bitmap.createBitmap(f.b,x,y,Math.min(280,w-x),dy);
        image(crop,"t"+f.at,false);crop.recycle();
      }
      f.b.recycle();
    }
    sleep(Math.max(0,3850-(uptimeMillis()-started)));read();dump("AFTER");shot("after");
    if(label!=null&&match("~"+expected)!=null)say("LINGERS "+test);
  }
  void run(String line)throws Exception{
    String[] a=line.split(";",3);
    test=a[0];say("CASE "+line);int pic=0;
    for(String raw:a[2].split(">")){
      String token=raw.trim();
      if(token.isEmpty())continue;
      if(token.equals("launchfilm")){
        shell("am force-stop "+APP);sleep(430);
        shell("am start -n "+ACT);
        long startTime=uptimeMillis();
        List<Sample> batch=new ArrayList<>();
        while(uptimeMillis()-startTime<4200&&batch.size()<46){
          int ms=(int)(uptimeMillis()-startTime);Bitmap view=ui.takeScreenshot();
          if(view!=null)batch.add(new Sample(view,ms));
          sleep(85);
        }
        for(Sample f:batch){image(f.b,"launch"+f.at,false);f.b.recycle();}
        sleep(1200);continue;
      }
      if(token.equals("priorPreview")||token.equals("currentPreview")){
        usePreview(token.equals("priorPreview"));launch(false);continue;
      }
      if(token.equals("start")||token.equals("fresh")){launch(token.equals("fresh"));continue;}
      if(token.equals("back")){back();continue;}
      if(token.equals("pageUp")) {
        read();
        if(!APP.equals(pkg))throw new Exception("Unexpected window "+pkg);
        for(Node v:nodes)if(v.scroll&&v.box.height()>h/7){
          say("Previous page: "+v.obj.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD));
          break;
        }
        sleep(790);continue;
      }
      if(token.equals("acceptExcess")){
        read();
        Node label=match("I checked the amount and allocation");
        Node target=null;
        if(label!=null && APP.equals(pkg))for(Node v:nodes)
          if(v.click && v.box.centerX()<label.box.centerX() && Math.abs(v.box.centerY()-label.box.centerY())<30)target=v;
        if(target==null)throw new Exception("Excess review control missing");
        tap(target);sleep(810);continue;
      }
      if(token.equals("down")||token.equals("up")){read();swipe(token.equals("up"));continue;}
      if(token.startsWith(":")){sleep(Integer.parseInt(token.substring(1)));continue;}
      if(token.startsWith("@")){sleep(180);read();dump("VIEW "+token);shot("view"+(++pic)+token.substring(1));continue;}
      if(token.startsWith("pause")){sleep(900);continue;}
      if(token.startsWith("hold ")){Node v=find(token.substring(5),5);
        long t=uptimeMillis();emit(t,0,v.box.centerX(),v.box.centerY());sleep(740);emit(t,1,v.box.centerX(),v.box.centerY());sleep(610);continue;}
      if(token.startsWith("=")){int p=token.indexOf(':');enter(token.substring(1,p),token.substring(p+1));continue;}
      if(token.startsWith("$")&&token.contains("=")){int p=token.indexOf('=');enter(token.substring(0,p),token.substring(p+1));continue;}
      boolean save=token.startsWith("!"),opt=token.startsWith("?"),assertion=token.startsWith("+");
      String target=(save||opt||assertion)?token.substring(1):token;
      Node n;
      if(target.equals("rightof")){
        Node proof=find("~text/plain",7);
        n=null;
        for(Node v:nodes)if(v.click&&v.box.centerX()>proof.box.right&&Math.abs(v.box.centerY()-proof.box.centerY())<50)n=v;
        if(n==null)throw new Exception("proof delete unavailable");
      }else n=find(target,opt?0:10);
      if(n==null)continue;
      if(!APP.equals(pkg) && !pkg.equals("com.google.android.documentsui") && !pkg.equals("com.android.documentsui"))throw new Exception("unexpected window "+pkg);
      if(save)confirm(n,a[1]);else if(!assertion){tap(n);sleep(810);}
    }
    read();dump("END "+test);if(a[1].isEmpty())shot("end");
  }
  @Override public void onStart(){
    try{
      ui=getUiAutomation();
      AccessibilityServiceInfo info=ui.getServiceInfo();info.flags|=AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS|AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;info.notificationTimeout=15;ui.setServiceInfo(info);
      dir=new File(getContext().getExternalFilesDir(null),"checks");dir.mkdirs();
      log=new PrintWriter(new File(dir,"trace.txt"),"UTF-8");
      Bitmap init=ui.takeScreenshot();w=init.getWidth();h=init.getHeight();init.recycle();
      say("Display "+w+"x"+h);
      BufferedReader input=new BufferedReader(new FileReader(new File(getContext().getExternalFilesDir(null),"plan.txt")));
      String line;while((line=input.readLine())!=null){
        if(line.equals("#slow")){slow=true;continue;}
        if(line.trim().isEmpty()||line.startsWith("#"))continue;
        try{run(line);}catch(Throwable e){say("BLOCKED "+test+" "+e);e.printStackTrace(log);read();dump("LAST");shot("blocked");}
      }
      say("FINISHED");log.close();finish(Activity.RESULT_OK,new Bundle());
    }catch(Throwable e){e.printStackTrace();if(log!=null){e.printStackTrace(log);log.flush();}finish(Activity.RESULT_CANCELED,new Bundle());}
  }
}
