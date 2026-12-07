package com.cctv.ipmanager

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

private data class Device(val ip:String, val ports:List<Int>, val kind:String, val online:Boolean=true)

class MainActivity : Activity() {
    private val pool = Executors.newFixedThreadPool(40)
    private val ports = listOf(80,443,554,8000,8080,34567,37777,21,22,23)
    private val devices = mutableListOf<Device>()
    private val freeCandidates = mutableListOf<String>()
    private val labels = mutableMapOf<String,String>()
    private val pins = mutableMapOf<String,String>()
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var status: TextView
    private var page = "scan"
    private var fa = true
    private var dark = true
    private var scanning = false
    private var monitor = false
    private var monitorThread: Thread? = null
    private val prefs by lazy { getSharedPreferences("cctv_manager", Context.MODE_PRIVATE) }
    private val bg get() = if(dark) 0xFF101923.toInt() else 0xFFF2F5F8.toInt()
    private val panel get() = if(dark) 0xFF1B2936.toInt() else 0xFFFFFFFF.toInt()
    private val fg get() = if(dark) 0xFFEAF1F7.toInt() else 0xFF182532.toInt()
    private val muted get() = if(dark) 0xFF9FB0BF.toInt() else 0xFF657586.toInt()
    private val accent = 0xFF24B6A5.toInt()

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState)
        fa = prefs.getBoolean("fa", true); dark = prefs.getBoolean("dark", true)
        labels.putAll(prefs.getString("labels", "")!!.split("\n").filter{it.contains("=")}.associate{it.substringBefore("=") to it.substringAfter("=")})
        pins.putAll(prefs.getString("pins", "")!!.split("\n").filter{it.contains("=")}.associate{it.substringBefore("=") to it.substringAfter("=")})
        buildShell(); showPage("scan")
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 44)
    }
    private fun t(en:String, faText:String)=if(fa) faText else en
    private fun buildShell(){
        root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(bg)}
        val header=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(18,16,18,12);setBackgroundColor(0xFF101923.toInt())}
        header.addView(TextView(this).apply{text="CCTV IP Manager";textSize=22f;setTextColor(0xFFFFFFFF.toInt());typeface=android.graphics.Typeface.DEFAULT_BOLD})
        header.addView(TextView(this).apply{text="v4.0 • Android";textSize=12f;setTextColor(0xFF9FB0BF.toInt())})
        root.addView(header)
        content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(14,12,14,12)}
        root.addView(ScrollView(this).apply{addView(content)},LinearLayout.LayoutParams(-1,0,1f))
        val nav=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL;setBackgroundColor(panel);setPadding(3,8,3,8)}
        val items=listOf("scan" to "Scan","board" to "Board","watch" to "Watch","pin" to "Pin","tools" to "Tools","settings" to "Settings")
        items.forEach{(key,label)->nav.addView(TextView(this).apply{text=label;gravity=Gravity.CENTER;textSize=10f;setTextColor(if(page==key)accent else muted);setPadding(4,8,4,8);setOnClickListener{showPage(key)}},LinearLayout.LayoutParams(0,-2,1f))}
        root.addView(nav);setContentView(root)
    }
    private fun showPage(which:String){page=which;content.removeAllViews();content.setBackgroundColor(bg)
        when(which){"scan"->scanPage();"board"->boardPage();"watch"->watchPage();"pin"->pinPage();"tools"->toolsPage();else->settingsPage()}
        // Refresh navigation selection without rebuilding the active page.
        (root.getChildAt(2) as? LinearLayout)?.let{nav->for(i in 0 until nav.childCount){val v=nav.getChildAt(i) as TextView;v.setTextColor(if(listOf("scan","board","watch","pin","tools","settings")[i]==page)accent else muted)}}
    }
    private fun heading(en:String,faText:String,sub:String=""){addText(t(en,faText),22,fg,true);if(sub.isNotEmpty())addText(sub,12,muted,false)}
    private fun addText(s:String,size:Int=14,color:Int=fg,bold:Boolean=false){content.addView(TextView(this).apply{text=s;textSize=size.toFloat();setTextColor(color);if(bold)typeface=android.graphics.Typeface.DEFAULT_BOLD;setPadding(2,7,2,7)})}
    private fun field(hint:String,value:String=""):EditText {val e=EditText(this).apply{setSingleLine(true);this.hint=hint;setText(value);textSize=14f;setTextColor(fg);setHintTextColor(muted);setPadding(12,7,12,7);setBackgroundColor(panel)};content.addView(e,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=7});return e}
    private fun button(label:String, action:()->Unit){content.addView(Button(this).apply{text=label;isAllCaps=false;setTextColor(0xFFFFFFFF.toInt());setBackgroundTintList(android.content.res.ColorStateList.valueOf(accent));setOnClickListener{action()}},LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=7})}
    private fun card(s:String){content.addView(TextView(this).apply{text=s;textSize=13f;setTextColor(fg);setPadding(12,12,12,12);setBackgroundColor(panel)},LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=7})}
    private fun defaultCidr():String {
        return try { val wm=applicationContext.getSystemService(WIFI_SERVICE) as WifiManager;val d=wm.dhcpInfo;val ip=d.ipAddress;val mask=d.netmask
            if(ip==0 || Integer.bitCount(mask) !in 24..30) "192.168.1.0/24" else {
                val network=ip and mask
                fun oct(x:Int):String = "${x and 255}.${(x shr 8) and 255}.${(x shr 16) and 255}.${(x shr 24) and 255}"
                "${oct(network)}/${Integer.bitCount(mask)}"
            }
        }catch(_:Exception){"192.168.1.0/24"}
    }
    private fun scanPage(){heading("Scan & Free IPs","اسکن و IPهای آزاد","TCP-based discovery • no root required")
        val net=field("Network CIDR (e.g. 192.168.1.0/24)",defaultCidr())
        val range=field("IP range (optional, e.g. 10-200)")
        val detect=CheckBox(this).apply{text=t("Detect camera ports","تشخیص پورت‌های دوربین");setTextColor(fg);isChecked=true};content.addView(detect)
        status=TextView(this).apply{setTextColor(accent);textSize=13f};content.addView(status)
        button(t("START SCAN","شروع اسکن")){startScan(net.text.toString().trim(),range.text.toString().trim(),detect.isChecked)}
        button(t("EXPORT CSV","خروجی CSV")){exportCsv()}
        renderDevices()
    }
    private fun startScan(cidr:String,range:String,detect:Boolean){if(scanning)return
        val parts=cidr.split("/");if(parts.size!=2){toast("Invalid CIDR");return}
        val base=parts[0].split(".").mapNotNull{it.toIntOrNull()};val prefix=parts[1].toIntOrNull()
        if(base.size!=4||base.any{it !in 0..255}||prefix==null||prefix !in 24..30){toast("Use a valid IPv4 /24 to /30 network");return}
        val lohi=if(range.isBlank()) listOf(1,254) else range.split("-").mapNotNull{it.trim().toIntOrNull()}
        if(lohi.size!=2||lohi[0] !in 1..254||lohi[1] !in lohi[0]..254){toast("Invalid host range");return}
        val prefixMask= if(prefix==0)0 else (-1 shl (32-prefix));val ipInt=(base[0] shl 24) or (base[1] shl 16) or (base[2] shl 8) or base[3];val network=ipInt and prefixMask
        val maxHosts=(1 shl (32-prefix))-2;val hostList=(lohi[0]..lohi[1]).filter{it<=maxHosts};val count=hostList.size;if(count==0||count>254){toast("No valid hosts in this network range");return}
        scanning=true;status.text=t("Scanning…","در حال اسکن…");devices.clear();renderDevices()
        val found=java.util.Collections.synchronizedList(mutableListOf<Device>());val done=AtomicInteger(0)
        for(host in hostList){pool.submit{
            val addr=network+host;val ip="${(addr ushr 24) and 255}.${(addr ushr 16) and 255}.${(addr ushr 8) and 255}.${addr and 255}"
            val opened=if(detect) ports.filter{p->tcpOpen(ip,p,450)} else emptyList()
            val alive=opened.isNotEmpty() || try{java.net.InetAddress.getByName(ip).isReachable(500)}catch(_:Exception){false}
            if(alive)found.add(Device(ip,opened,kind(opened)))
            val n=done.incrementAndGet();runOnUiThread{status.text="${t("Scanned","اسکن‌شده")}: $n / $count"}
            if(n>=count)runOnUiThread{devices.clear();devices.addAll(found.sortedBy{it.ip});freeCandidates.clear();freeCandidates.addAll(hostList.map{h->val a=network+h; "${(a ushr 24) and 255}.${(a ushr 16) and 255}.${(a ushr 8) and 255}.${a and 255}"}.filter{ip->found.none{it.ip==ip}});scanning=false;status.text=t("Scan complete","اسکن تمام شد")+" • ${devices.size}";renderDevices()}
        }}
    }
    private fun tcpOpen(ip:String,port:Int,timeout:Int):Boolean{return try{Socket().use{it.connect(InetSocketAddress(ip,port),timeout);true}}catch(_:Exception){false}}
    private fun kind(p:List<Int>)=when{554 in p||8000 in p||34567 in p||37777 in p->"Camera / NVR";p.isNotEmpty()->"Network device";else->"Host (ICMP)"}
    private fun renderDevices(){if(page!="scan"&&page!="board")return
        // Remove previous dynamic list after the action controls.
        if(page=="scan") { while(content.childCount>8)content.removeViewAt(content.childCount-1) }
        else content.removeAllViews()
        if(page=="board")heading("Camera Board","تابلوی دوربین‌ها","Last scan results")
        addText("${t("Online devices","دستگاه‌های فعال")}: ${devices.size}",15,accent,true)
        if(devices.isEmpty())card(t("No scan results yet. Start a scan first.","هنوز نتیجه‌ای نیست؛ ابتدا اسکن را اجرا کنید."))
        devices.forEach{d->card("● ${labels[d.ip]?.let{"$it • "}?:""}${d.ip}\n${d.kind}\n${t("Open ports","پورت‌های باز")}: ${d.ports.joinToString().ifBlank{"—"}}\nMAC: ${t("Unavailable without root","بدون روت قابل دسترسی نیست")}")}
        if(page=="scan" && freeCandidates.isNotEmpty()){addText(t("Possible free IPs (no response)","IPهای احتمالاً آزاد (بدون پاسخ)"),15,accent,true);addText(freeCandidates.take(50).joinToString("   "),12,muted);if(freeCandidates.size>50)addText("+ ${freeCandidates.size-50} more",11,muted);addText(t("No response does not prove an IP is free; firewall or Wi-Fi isolation may hide devices.","عدم پاسخ، آزاد بودن IP را قطعی نمی‌کند؛ فایروال یا جداسازی Wi-Fi ممکن است دستگاه را پنهان کند."),11,muted)}
    }
    private fun boardPage(){renderDevices();button(t("Refresh from scan","به‌روزرسانی با اسکن")){showPage("scan")}}
    private fun watchPage(){heading("Live Watch","پایش زنده","Checks IP availability periodically (TCP/ICMP). MAC-level unplug detection requires root.")
        val cidr=field("Network CIDR",defaultCidr());val interval=field("Interval seconds","10");val info=TextView(this).apply{setTextColor(accent);text="Stopped"};content.addView(info)
        button(t("START WATCH","شروع پایش")){val sec=interval.text.toString().toLongOrNull();if(sec==null||sec !in 3..300){toast("Interval: 3–300 seconds");return@button};if(monitor){toast("Already running");return@button};monitor=true;info.text=t("Monitoring…","در حال پایش…");val snapshot=devices.map{it.ip};monitorThread=Thread{while(monitor){val now=snapshot.filter{ip->listOf(80,443,554,8000).any{tcpOpen(ip,it,500)}}.toSet();val missing=snapshot.toSet()-now;runOnUiThread{info.text="Online: ${now.size} • Offline: ${missing.size}"};try{Thread.sleep(sec*1000)}catch(_:Exception){}}}.also{it.start()}}
        button(t("STOP WATCH","توقف پایش")){monitor=false;info.text=t("Stopped","متوقف شد")}
    }
    private fun quickHosts(cidr:String):List<String>{return try{val a=cidr.substringBefore('/').split('.').map{it.toInt()};if(a.size!=4) return emptyList();(1..254).map{"${a[0]}.${a[1]}.${a[2]}.$it"}}catch(_:Exception){emptyList()}}
    private fun pinPage(){heading("Pin IP","تثبیت IP","Android no-root mode: stores a logical IP ↔ MAC reservation. It does not modify system ARP.")
        val ip=field("IPv4 address");val mac=field("MAC address");button(t("SAVE PIN","ذخیره اتصال")){val a=ip.text.toString().trim();val m=mac.text.toString().trim();if(!a.matches(Regex("^(\\d{1,3}\\.){3}\\d{1,3}$"))||m.isBlank()){toast("Enter valid IP and MAC");return@button};pins[a]=m;saveMaps();showPage("pin")}
        pins.forEach{(a,m)->card("$a  ↔  $m")}
    }
    private fun toolsPage(){heading("Tools","ابزارها")
        addText("RTSP Address Finder",16,accent,true);val host=field("Camera IP");val port=field("RTSP port","554");val user=field("Username (optional)");val pass=field("Password (optional)");val result=TextView(this).apply{setTextColor(fg)};content.addView(result)
        button(t("TEST RTSP","تست RTSP")){val p=port.text.toString().toIntOrNull();if(p==null||p !in 1..65535){toast("Invalid port");return@button};val h=host.text.toString();pool.submit{val msg=try{Socket().use{s->s.connect(InetSocketAddress(h,p),1800);s.soTimeout=1800;val auth=if(user.text.isNotBlank())"Authorization: Basic "+android.util.Base64.encodeToString("${user.text}:$pass".toByteArray(),android.util.Base64.NO_WRAP)+"\r\n" else "";s.getOutputStream().write(("DESCRIBE rtsp://$h:$p/ RTSP/1.0\r\nCSeq: 1\r\n$authAccept: application/sdp\r\n\r\n").toByteArray());s.getInputStream().bufferedReader().readLine()?:"No response"}}catch(e:Exception){e.message?:"Connection failed"};runOnUiThread{result.text=msg}}}
        addText("Storage Calculator",16,accent,true);val mb=field("Camera bitrate (Mbps)","4096");val cams=field("Number of cameras","8");val days=field("Days","30");val hours=field("Recording hours/day","24");val storage=TextView(this).apply{setTextColor(fg)};content.addView(storage)
        button(t("CALCULATE","محاسبه")){try{val b=mb.text.toString().toDouble();val c=cams.text.toString().toInt();val d=days.text.toString().toInt();val h=hours.text.toString().toDouble();require(b>0&&c>0&&d>0&&h in 0.1..24.0);val tb=b*c*3600*h*d/8/1_000_000;storage.text="%.2f TB (approx.)".format(tb)}catch(_:Exception){toast("Check values")}}
        addText("Duplicate IP / MAC",16,accent,true);card("IP duplicates are not confirmed by TCP scanning alone. MAC duplicate detection requires ARP visibility (root / supported network adapter).")
    }
    private fun settingsPage(){heading("Settings","تنظیمات")
        val language=Switch(this).apply{text=t("Persian language","زبان فارسی");isChecked=fa;setTextColor(fg);setOnCheckedChangeListener{_,v->fa=v;prefs.edit().putBoolean("fa",v).apply();showPage("settings")}};content.addView(language)
        val theme=Switch(this).apply{text=t("Dark theme","پوسته تیره");isChecked=dark;setTextColor(fg);setOnCheckedChangeListener{_,v->dark=v;prefs.edit().putBoolean("dark",v).apply();buildShell();showPage(page)}};content.addView(theme)
        card("CCTV IP Manager Android 4.0\nNo root required. Network discovery is limited by Android permissions and Wi-Fi isolation.")
        button(t("CLEAR SAVED DATA","پاک کردن اطلاعات ذخیره‌شده")){labels.clear();pins.clear();saveMaps();toast("Saved data cleared")}
    }
    private fun saveMaps(){prefs.edit().putString("labels",labels.entries.joinToString("\n"){it.key+"="+it.value}).putString("pins",pins.entries.joinToString("\n"){it.key+"="+it.value}).apply()}
    private fun exportCsv(){val rows=buildString{append("IP,Type,Ports,MAC\n");devices.forEach{append("${it.ip},${it.kind},\"${it.ports.joinToString(";")}\",N/A\n")}};val i=Intent(Intent.ACTION_SEND).apply{type="text/csv";putExtra(Intent.EXTRA_TEXT,rows)};startActivity(Intent.createChooser(i,"Export scan results"))}
    private fun toast(s:String){Toast.makeText(this,s,Toast.LENGTH_LONG).show()}
    override fun onDestroy(){monitor=false;pool.shutdownNow();super.onDestroy()}
}
