
(function(){
  var W=640,H=480,MAX=4;
  function setupMap(card){
    var svg=card.querySelector('svg.map'), day=svg.getAttribute('data-day');
    var v={x:0,y:0,w:W,h:H};
    function apply(){svg.setAttribute('viewBox',v.x+' '+v.y+' '+v.w+' '+v.h);svg.classList.toggle('zoomed',v.w<W-0.5);}
    function clamp(){v.w=Math.min(W,Math.max(W/MAX,v.w));v.h=v.w*H/W;v.x=Math.min(W-v.w,Math.max(0,v.x));v.y=Math.min(H-v.h,Math.max(0,v.y));}
    function zoomAt(f,cx,cy){
      if(cx==null){cx=v.x+v.w/2;cy=v.y+v.h/2;}
      var nw=Math.min(W,Math.max(W/MAX,v.w/f)),k=nw/v.w;
      v.x=cx-(cx-v.x)*k;v.y=cy-(cy-v.y)*k;v.w=nw;v.h=nw*H/W;clamp();apply();
    }
    function toSvg(cx,cy){var r=svg.getBoundingClientRect();return{x:v.x+(cx-r.left)/r.width*v.w,y:v.y+(cy-r.top)/r.height*v.h};}
    card.querySelectorAll('.zoom button').forEach(function(b){
      b.addEventListener('click',function(){var z=b.getAttribute('data-z');
        if(z==='in')zoomAt(1.5);else if(z==='out')zoomAt(1/1.5);else{v={x:0,y:0,w:W,h:H};apply();}});
    });
    svg.addEventListener('wheel',function(e){
      if(!(e.ctrlKey||e.metaKey||v.w<W-0.5))return;
      e.preventDefault();var p=toSvg(e.clientX,e.clientY);zoomAt(e.deltaY<0?1.2:1/1.2,p.x,p.y);
    },{passive:false});
    var ptrs={},start=null,moved=0,pinch=null;
    svg.addEventListener('pointerdown',function(e){
      ptrs[e.pointerId]={x:e.clientX,y:e.clientY};moved=0;
      var ids=Object.keys(ptrs);
      if(ids.length===2){var a=ptrs[ids[0]],b=ptrs[ids[1]];pinch={d:Math.hypot(a.x-b.x,a.y-b.y),w:v.w};start=null;}
      else if(v.w<W-0.5||e.pointerType==='mouse'){start={x:e.clientX,y:e.clientY,vx:v.x,vy:v.y};}
    });
    svg.addEventListener('pointermove',function(e){
      if(!ptrs[e.pointerId])return;ptrs[e.pointerId]={x:e.clientX,y:e.clientY};
      var ids=Object.keys(ptrs);
      if(pinch&&ids.length===2){var a=ptrs[ids[0]],b=ptrs[ids[1]];var d=Math.hypot(a.x-b.x,a.y-b.y);
        var m=toSvg((a.x+b.x)/2,(a.y+b.y)/2);zoomAt(v.w/(pinch.w*pinch.d/d),m.x,m.y);moved=99;return;}
      if(!start)return;
      var dx=e.clientX-start.x,dy=e.clientY-start.y;moved=Math.max(moved,Math.abs(dx)+Math.abs(dy));
      if(moved>4&&v.w<W-0.5){svg.classList.add('drag');var r=svg.getBoundingClientRect();
        v.x=start.vx-dx/r.width*v.w;v.y=start.vy-dy/r.height*v.h;clamp();apply();}
    });
    function up(e){delete ptrs[e.pointerId];if(Object.keys(ptrs).length<2)pinch=null;start=null;svg.classList.remove('drag');}
    svg.addEventListener('pointerup',up);svg.addEventListener('pointercancel',up);svg.addEventListener('pointerleave',up);
    svg.querySelectorAll('.pin').forEach(function(p){
      function go(){if(moved>6)return;focusItem(day,p.getAttribute('data-pin'),true);}
      p.addEventListener('click',go);
      p.addEventListener('keydown',function(e){if(e.key==='Enter'||e.key===' '){e.preventDefault();moved=0;go();}});
    });
  }
  var timer;
  function focusItem(day,n,scroll){
    document.querySelectorAll('.item.hl').forEach(function(x){x.classList.remove('hl');});
    document.querySelectorAll('.pin.on').forEach(function(x){x.classList.remove('on');});
    var it=document.getElementById(day+'-p'+n);if(!it)return;
    var pin=document.querySelector('svg[data-day="'+day+'"] .pin[data-pin="'+n+'"]');if(pin)pin.classList.add('on');
    void it.offsetWidth;it.classList.add('hl');
    if(scroll)it.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'center'});
    if(location.hash!=='#'+it.id&&history.replaceState)history.replaceState(null,'','#'+it.id);
    clearTimeout(timer);timer=setTimeout(function(){it.classList.remove('hl');if(pin)pin.classList.remove('on');},4000);
  }
  document.querySelectorAll('.mapcard').forEach(setupMap);
  document.querySelectorAll('.item[data-pin]').forEach(function(it){
    it.addEventListener('click',function(e){if(e.target.closest('a'))return;var d=it.id.split('-')[0];focusItem(d,it.getAttribute('data-pin'),false);});
  });
  // checklist: remember ticks on this device
  var KEY='busan-winter-todo',saved={};try{saved=JSON.parse(localStorage.getItem(KEY)||'{}');}catch(e){}
  document.querySelectorAll('.todo li').forEach(function(li,i){
    var box=li.querySelector('.box');
    function set(on){box.setAttribute('aria-pressed',on?'true':'false');li.classList.toggle('done',on);}
    set(!!saved[i]);
    box.addEventListener('click',function(){var on=box.getAttribute('aria-pressed')!=='true';set(on);saved[i]=on;try{localStorage.setItem(KEY,JSON.stringify(saved));}catch(e){}});
  });
})();
