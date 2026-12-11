package com.yamada.embypocket;
import android.app.*;import android.os.*;import android.content.*;import android.net.Uri;import android.view.*;import android.widget.*;import android.text.*;import java.util.*;import java.io.*;
public final class ServerIconsActivity extends Activity{
 private String category="local";private String server;private LinearLayout content;private TextView status;private boolean busy;private final java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();private final Handler main=new Handler(Looper.getMainLooper());
 protected void onCreate(Bundle b){super.onCreate(b);Theme.load(this);server=b==null?getIntent().getStringExtra("server_id"):b.getString("server_id");category=b!=null?b.getString("icon_category","local"):getPreferences(0).getString("group","local");if(server==null||PocketApp.store().server(server)==null){finish();return;}
  Server live=PocketApp.store().server(server);
  if(live==null){PocketApp.store().load();live=PocketApp.store().server(server);}
  if(live==null){Toast.makeText(this,"找不到这个服务器，请返回刷新后再试",Toast.LENGTH_LONG).show();finish();return;}getWindow().setStatusBarColor(Ui.BG);getWindow().setNavigationBarColor(Ui.BG);getWindow().getDecorView().setSystemUiVisibility(Ui.systemBarIconFlags(this));render();loadBundled();}
 private void loadBundled(){
  busy=true;status.setText("正在准备本地图标…");
  worker.execute(()->{String error=null;try{ServerIconStore.ensureBundledLocal(this);}catch(Exception e){error="内置图标载入失败："+e.getMessage();}
   final String message=error;main.post(()->{if(isFinishing()||isDestroyed())return;busy=false;render();if(message!=null)status.setText(message);});});
 }
 protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putString("server_id",server);b.putString("icon_category",category);}
 private TextView text(String v,int size,int color){TextView t=new TextView(this);t.setText(v);t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,size*fontCap());t.setTextColor(color);t.setIncludeFontPadding(false);return t;}
 /** The device font scale still applies, but capped so controls keep their geometry. */
 private float fontCap(){float f=getResources().getConfiguration().fontScale;return Math.min(1f,1.25f/Math.max(.5f,f));}
 private int dp(float n){return Ui.dp(this,n);}private TextView action(String v,Runnable r){TextView t=text(v,14,Ui.TEXT);t.setGravity(Gravity.CENTER);t.setPadding(dp(12),dp(10),dp(12),dp(10));t.setMinHeight(dp(46));t.setBackground(Ui.round(Ui.CARD,dp(15)));t.setOnClickListener(w->{if(!busy)r.run();});return t;}
 private List<ServerIconStore.Entry> icons(){try{return ServerIconStore.list(this,category);}catch(Exception e){return java.util.Collections.emptyList();}}
 private void assign(String id){try{ServerIconStore.assign(this,server,id);}catch(Exception e){Toast.makeText(this,"图标保存失败",0).show();}}
 private void render(){if(busy)return;content=new LinearLayout(this);content.setOrientation(1);content.setPadding(dp(20),dp(20),dp(20),dp(28));content.setBackgroundColor(Ui.BG);setContentView(content);Server s=PocketApp.store().server(server);LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);top.addView(action("返回",()->finish()));TextView title=text("服务器图标",23,Ui.TEXT);title.setTypeface(null,1);LinearLayout.LayoutParams tl=new LinearLayout.LayoutParams(0,-2,1);tl.leftMargin=dp(12);top.addView(title,tl);content.addView(top);TextView hint=text((s==null?"":ServerLabels.displayName(s))+" · 图标仅保存在本机",12,Ui.TEXT_DIM);hint.setPadding(0,dp(14),0,dp(16));content.addView(hint);
 LinearLayout controls=new LinearLayout(this);TextView url=action("URL 导入",()->urlDialog()),local=action("本地导入",()->pick());controls.addView(url,new LinearLayout.LayoutParams(0,-2,1));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=dp(10);controls.addView(local,lp);content.addView(controls);status=text("PNG / GIF · ZIP 图标包 / JSON 图标目录\n图标可离线使用 · 长按本地图标可删除",12,Ui.TEXT_DIM);status.setPadding(0,dp(12),0,dp(16));content.addView(status);
 content.addView(action("恢复默认服务器图标",()->{assign("");render();}));List<ServerIconStore.Pack> packs;try{packs=ServerIconStore.packs(this);}catch(Exception e){packs=Collections.emptyList();}
 String groupName="本地图标",groupDesc="";boolean found="local".equals(category);for(ServerIconStore.Pack pack:packs)if(imported(pack.id)&&pack.id.equals(category)){groupName=pack.name;groupDesc=pack.description;found=true;}if(!found)category="local";
 LinearLayout grouping=new LinearLayout(this);grouping.setGravity(Gravity.CENTER_VERTICAL);LinearLayout names=new LinearLayout(this);names.setOrientation(1);TextView gn=text(groupName,16,Ui.TEXT);gn.setTypeface(null,1);gn.setMaxLines(1);gn.setEllipsize(TextUtils.TruncateAt.END);UiStyle.protect(gn);names.addView(gn);if(!groupDesc.isEmpty()){TextView gd=text(groupDesc,12,Ui.TEXT_DIM);gd.setMaxLines(1);gd.setEllipsize(TextUtils.TruncateAt.END);gd.setPadding(0,dp(5),dp(10),0);UiStyle.protect(gd);names.addView(gd);}grouping.addView(names,new LinearLayout.LayoutParams(0,-2,1));TextView choose=action("切换分组",()->showGroups());choose.setSingleLine(true);
 LinearLayout.LayoutParams chooseLp=new LinearLayout.LayoutParams(-2,dp(46));chooseLp.leftMargin=dp(8);grouping.addView(choose,chooseLp);LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(-1,-2);gp.topMargin=dp(18);content.addView(grouping,gp);
 groupTitle=gn; description=gdFor(names); count=text("",14,Ui.TEXT_DIM);count.setPadding(0,dp(12),0,dp(6));content.addView(count);
LinearLayout searchRow=new LinearLayout(this);searchRow.setGravity(Gravity.CENTER_VERTICAL);
 final EditText search=new EditText(this);search.setSingleLine(true);search.setHint("搜索图标名称或 ID");
 search.setTextColor(Ui.TEXT);search.setHintTextColor(Ui.TEXT_DIM);search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,13*fontCap());
 search.setBackground(Ui.inputSurface(this));search.setPadding(dp(12),dp(9),dp(12),dp(9));
 searchRow.addView(search,new LinearLayout.LayoutParams(0,dp(44),1));
 ServerIconStore.Pack activePack=null;for(ServerIconStore.Pack pack:packs)if(pack.id.equals(category)){activePack=pack;break;}
 final ServerIconStore.Pack currentPack=activePack;
 if(currentPack!=null&&currentPack.updatable()){
     TextView update=action("更新",()->updatePack(currentPack));
     update.setSingleLine(true);update.setContentDescription("从原地址重新下载这个图标库");
     LinearLayout.LayoutParams up=new LinearLayout.LayoutParams(-2,dp(44));up.leftMargin=dp(8);searchRow.addView(update,up);
 }
 LinearLayout.LayoutParams srp=new LinearLayout.LayoutParams(-1,-2);srp.topMargin=dp(10);content.addView(searchRow,srp);
 final java.util.List<ServerIconStore.Entry> allIcons=icons();
 search.addTextChangedListener(new android.text.TextWatcher(){
     public void beforeTextChanged(CharSequence s,int st,int c,int a){}
     public void onTextChanged(CharSequence s,int st,int b,int c){
         String term=s==null?"":s.toString().trim().toLowerCase(java.util.Locale.ROOT);
         adapter.items.clear();
         for(ServerIconStore.Entry e:allIcons) if(term.isEmpty()
                 || e.name.toLowerCase(java.util.Locale.ROOT).contains(term) || e.id.startsWith(term)) adapter.items.add(e);
         adapter.notifyDataSetChanged();updateCount();
     }
     public void afterTextChanged(android.text.Editable e){}
 });
 grid=new GridView(this);grid.setNumColumns(3);grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);content.addView(grid,new LinearLayout.LayoutParams(-1,0,1));
 adapter=new IconsAdapter();adapter.items.addAll(icons());selected=ServerIconStore.selected(this,server);grid.setAdapter(adapter);updateCount();
 grid.setOnItemClickListener((p,v,pos,id)->{if(!busy){assign(adapter.getItem(pos).id);selected=ServerIconStore.selected(this,server);adapter.notifyDataSetChanged();}});
 grid.setOnItemLongClickListener((p,v,pos,id)->{if(busy||!"local".equals(category))return false;deleteLocal(adapter.getItem(pos));return true;});
 }
 private void updatePack(ServerIconStore.Pack pack){
     if(busy)return;busy=true;status.setText("正在从原地址更新「"+pack.name+"」…");
     worker.execute(()->{
         String message;
         try{int total=ServerIconStore.refreshPack(this,pack.id).size();message="更新完成，共 "+total+" 枚图标";}
         catch(Exception e){message="更新失败："+(e.getMessage()==null?"无法下载":e.getMessage());}
         final String summary=message;
         main.post(()->{if(isFinishing()||isDestroyed())return;busy=false;render();status.setText(summary);});
     });
 }
 private void deleteLocal(ServerIconStore.Entry entry){
  new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle("删除图标").setMessage("从本地图标移除「"+entry.name+"」？若没有其他分组保留此图标，使用它的服务器将恢复默认图标。")
   .setNegativeButton("取消",null).setPositiveButton("删除",(d,w)->{
    if(busy)return;
    try{ServerIconStore.deleteLocalIcon(this,entry.id);adapter.items.clear();adapter.items.addAll(icons());selected=ServerIconStore.selected(this,server);adapter.notifyDataSetChanged();updateCount();}
    catch(IOException e){Toast.makeText(this,"图标删除失败",Toast.LENGTH_SHORT).show();}
   }).show();
 }
 private TextView gdFor(LinearLayout names){if(names.getChildCount()>1)return (TextView)names.getChildAt(1);TextView t=text("",12,Ui.TEXT_DIM);t.setMaxLines(2);names.addView(t);t.setVisibility(View.GONE);return t;}
 private GridView grid; private IconsAdapter adapter; private TextView groupTitle,description,count; private String selected;
 private void updateCount(){int n=adapter.getCount();count.setText(!busy&&n==0?"此分组暂无图标":"图标 · "+n+" 枚");}
 private final class Tile extends LinearLayout {
  final ServerIconView image; final TextView label,mark;
  Tile(){super(ServerIconsActivity.this);setOrientation(VERTICAL);setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);setPadding(dp(3),dp(8),dp(3),dp(6));
   image=new ServerIconView(ServerIconsActivity.this);addView(image,new LinearLayout.LayoutParams(dp(64),dp(64)));
   label=text("",12,Ui.TEXT);UiStyle.protect(label);label.setGravity(Gravity.CENTER);label.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);label.setMaxLines(2);label.setEllipsize(TextUtils.TruncateAt.END);addView(label,new LinearLayout.LayoutParams(-1,dp(40)));
   mark=text("",10,Theme.get().accentText);mark.setGravity(Gravity.CENTER);addView(mark,new LinearLayout.LayoutParams(-1,dp(14)));}
 }
 private final class IconsAdapter extends BaseAdapter {
  final ArrayList<ServerIconStore.Entry> items=new ArrayList<>();public int getCount(){return items.size();}public ServerIconStore.Entry getItem(int pos){return items.get(pos);}public long getItemId(int pos){return pos;}
  public View getView(int pos,View recycled,ViewGroup parent){Tile tile=recycled==null?new Tile():(Tile)recycled;ServerIconStore.Entry e=getItem(pos);
   if(busy)tile.image.bindPreview(e);else tile.image.bindEntry(e);tile.label.setText(e.name);boolean checked=!busy&&e.id.equals(selected);tile.mark.setText(checked?"●":"");tile.setContentDescription(e.name+(checked?"，已选择":""));return tile;}
 }
 private boolean imported(String id){return id!=null&&!id.isEmpty()&&!"local".equals(id)&&!"all".equals(id)&&!"legacy".equals(id);}
 private void groupMenu(String id,String name){String[] ops=imported(id)?new String[]{"清空分组","删除分组"}:new String[]{"清空分组"};
  new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle(name).setItems(ops,(d,i)->new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle(ops[i]).setMessage("确定"+(i==0?"清空":"删除")+"「"+name+"」？此操作无法撤销。").setNegativeButton("取消",null).setPositiveButton("确定",(dlg,btn)->{
   try{if(i==0)ServerIconStore.clearPack(this,id);else{ServerIconStore.deletePack(this,id);if(id.equals(category)){category="local";getPreferences(0).edit().putString("group",category).apply();}}render();}catch(Exception e){Toast.makeText(this,"分组操作失败",Toast.LENGTH_SHORT).show();}
  }).show()).show();}
 private void showGroups(){
 if(busy)return;List<ServerIconStore.Pack> packs;try{packs=ServerIconStore.packs(this);}catch(Exception e){Toast.makeText(this,"分组读取失败",0).show();return;}
 Dialog sheet=new Dialog(this,Ui.alertTheme(this));sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(dp(18),dp(16),dp(18),dp(18));box.setBackground(Ui.round(Ui.BG_ELEV,dp(24)));LinearLayout heading=new LinearLayout(this);heading.setGravity(Gravity.CENTER_VERTICAL);TextView title=text("选择图标分组",20,Ui.TEXT);title.setTypeface(null,1);heading.addView(title,new LinearLayout.LayoutParams(0,-2,1));heading.addView(action("关闭",sheet::dismiss));box.addView(heading);ScrollView scroll=new ScrollView(this);scroll.setVerticalScrollBarEnabled(false);LinearLayout list=new LinearLayout(this);list.setOrientation(1);scroll.addView(list);int localCount=0;for(ServerIconStore.Pack p:packs)if("local".equals(p.id))localCount=p.iconIds.size();addGroup(list,sheet,"local","本地图标","",localCount);for(ServerIconStore.Pack pack:packs)if(imported(pack.id))addGroup(list,sheet,pack.id,pack.name,pack.description,pack.iconIds.size());int height=Math.min(dp(420),getResources().getDisplayMetrics().heightPixels/2);box.addView(scroll,new LinearLayout.LayoutParams(-1,packs.size()>4?height:-2));sheet.setContentView(box);Window w=sheet.getWindow();w.setBackgroundDrawableResource(android.R.color.transparent);w.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);sheet.show();w.setLayout(Math.min(dp(480),getResources().getDisplayMetrics().widthPixels-dp(20)),-2);}
 private void addGroup(LinearLayout list,Dialog sheet,String id,String name,String desc,int total){boolean checked=category.equals(id);LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(dp(12),dp(12),dp(12),dp(12));row.setBackground(Ui.round(checked?Ui.alpha(Ui.ACCENT,.12f):Ui.CARD,dp(16)));TextView mark=text(checked?"✓":"○",18,checked?Theme.get().accentText:Ui.TEXT_MUTE);mark.setGravity(Gravity.CENTER);row.addView(mark,new LinearLayout.LayoutParams(dp(30),dp(40)));LinearLayout textBox=new LinearLayout(this);textBox.setOrientation(1);TextView title=text(name,15,Ui.TEXT);title.setMaxLines(2);title.setTypeface(null,1);UiStyle.protect(title);textBox.addView(title);TextView sub=text(total+" 枚"+(desc.isEmpty()?"":" · "+desc),12,Ui.TEXT_DIM);sub.setMaxLines(2);sub.setEllipsize(TextUtils.TruncateAt.END);sub.setPadding(0,dp(4),0,0);UiStyle.protect(sub);textBox.addView(sub);row.addView(textBox,new LinearLayout.LayoutParams(0,-2,1));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);list.addView(row,lp);row.setContentDescription(name+"，"+total+"枚"+(checked?"，已选择":""));row.setOnLongClickListener(v->{sheet.dismiss();groupMenu(id,name);return true;});row.setOnClickListener(v->{category=id;getPreferences(0).edit().putString("group",id).apply();sheet.dismiss();render();});}
 private void urlDialog(){EditText input=new EditText(this);input.setTextColor(Ui.TEXT);input.setHintTextColor(Ui.TEXT_DIM);input.setHint("https://… 图标或图标包地址");input.setSingleLine(true);input.setInputType(17);input.setBackground(Ui.inputSurface(this));LinearLayout fields=new LinearLayout(this);fields.setPadding(dp(18),dp(8),dp(18),dp(8));fields.addView(input,new LinearLayout.LayoutParams(-1,dp(50)));AlertDialog dialog=new AlertDialog.Builder(this,Ui.alertTheme(this)).setTitle("URL 导入").setView(fields).setNegativeButton("取消",null).setPositiveButton("下载到本机",null).create();dialog.show();dialog.getButton(-1).setOnClickListener(v->{String value=input.getText().toString().trim();if(!(value.startsWith("https://")||value.startsWith("http://"))){input.setError("请输入 HTTP 或 HTTPS 地址");return;}dialog.dismiss();runImport(()->ServerIconStore.importUrl(this,value));});}
 private void pick(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("*/*");try{startActivityForResult(i,841);}catch(Exception e){Toast.makeText(this,"没有可用的文件选择器",0).show();}}
 protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request!=841||result!=RESULT_OK||data==null||data.getData()==null)return;Uri uri=data.getData();String name="本地图标";try(android.database.Cursor c=getContentResolver().query(uri,new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())name=c.getString(0);}catch(Exception ignored){}final String n=name;runImport(()->{try(InputStream in=getContentResolver().openInputStream(uri)){return ServerIconStore.importStream(this,in,n);}});}
 interface Importer{List<ServerIconStore.Entry> run()throws Exception;}
 // Worker callbacks only enqueue data; one main-thread drain serves an entire burst.
 private final class PreviewBatch implements ServerIconStore.Preview,Runnable {
  final ArrayList<ServerIconStore.Entry> pending=new ArrayList<>();String id="local",name="本地图标",desc="",progress;int skipped;boolean posted,reset;
  private void schedule(){if(!posted){posted=true;main.postDelayed(this,100);}}
  public synchronized void onPack(String id,String name,String desc){this.id=imported(id)?id:"local";this.name=imported(id)?name:"本地图标";this.desc=desc;pending.clear();reset=true;schedule();}
  public synchronized void onIcon(ServerIconStore.Entry e){pending.add(e);schedule();}
  synchronized void progress(int done,int total,int failed){skipped=failed;progress="正在下载图标 "+done+" / "+total+(failed>0?" · 已跳过 "+failed+" 枚失效图标":"");schedule();}
  public synchronized void run(){posted=false;if(!busy||isFinishing()||isDestroyed())return;
   boolean changed=reset||!pending.isEmpty();if(reset){adapter.items.clear();groupTitle.setText(name);description.setText(desc);description.setVisibility(TextUtils.isEmpty(desc)?View.GONE:View.VISIBLE);reset=false;}
   if(changed){adapter.items.addAll(pending);pending.clear();adapter.notifyDataSetChanged();updateCount();}if(progress!=null){status.setText(progress);progress=null;}}
 }
 private void runImport(Importer task){if(busy)return;busy=true;status.setText("正在导入并保存到本机…");groupTitle.setText("导入预览");description.setVisibility(View.GONE);
  adapter=new IconsAdapter();grid.setAdapter(adapter);updateCount();PreviewBatch batch=new PreviewBatch();
  worker.execute(()->{String message;boolean ok=false;
   try{ServerIconStore.setPreview(batch);ServerIconStore.setProgress(batch::progress);List<ServerIconStore.Entry> result=task.run();ok=true;message="已保存 "+result.size()+" 枚图标"+(batch.skipped>0?" · 跳过 "+batch.skipped+" 枚失效图标":"")+"，点选即可应用。";}
   catch(Exception e){message="导入失败："+(e.getMessage()==null?"文件无法读取":e.getMessage());}
   finally{ServerIconStore.setPreview(null);ServerIconStore.setProgress(null);}
   final String summary=message;final boolean success=ok;main.post(()->{main.removeCallbacks(batch);if(isFinishing()||isDestroyed())return;busy=false;if(success)category=batch.id;render();status.setText(summary);});
  });}
 protected void onDestroy(){worker.shutdownNow();main.removeCallbacksAndMessages(null);super.onDestroy();}
}
