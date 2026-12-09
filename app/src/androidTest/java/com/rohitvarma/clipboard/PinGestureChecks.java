package com.rohitvarma.clipboard;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Real attached native views verify that interruption cancels a move while a release commits it.
 * Only synthetic row tags are used; no history or preferences are accessed. */
final class PinGestureChecks {
 static int run(Instrumentation test) throws Exception {
  int checks=0;
  for(boolean cancel:new boolean[]{true,false}){
   Context context=test.getTargetContext();WindowManager windows=context.getSystemService(WindowManager.class);
   ScrollView[] scroll={null};PinReorder[] gesture={null};View[] grip={null};int[] result={-1,-1};CountDownLatch dropped=new CountDownLatch(1);
   try {
    test.runOnMainSync(()->{
     scroll[0]=new ScrollView(context);LinearLayout list=new LinearLayout(context);list.setOrientation(LinearLayout.VERTICAL);scroll[0].addView(list);
     LinearLayout row=new LinearLayout(context);ClipStore.Item first=new ClipStore.Item();first.id=1;first.pinned=true;row.setTag(first);list.addView(row,new LinearLayout.LayoutParams(-1,160));
     LinearLayout second=new LinearLayout(context);ClipStore.Item next=new ClipStore.Item();next.id=2;next.pinned=true;second.setTag(next);list.addView(second,new LinearLayout.LayoutParams(-1,160));
     grip[0]=new View(context);row.addView(grip[0],new LinearLayout.LayoutParams(100,100));
     gesture[0]=new PinReorder(scroll[0],list,row,1,new PinReorder.Listener(){public void started(java.util.List<Long> shown){}public void dropped(long id,int from,int to){result[0]=from;result[1]=to;dropped.countDown();}});
     WindowManager.LayoutParams lp=new WindowManager.LayoutParams(480,700,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT);lp.gravity=Gravity.TOP|Gravity.START;lp.x=20;lp.y=100;windows.addView(scroll[0],lp);
    });test.waitForIdleSync();
    test.runOnMainSync(()->{
     if(scroll[0].getChildAt(0).getHeight()<320)throw new AssertionError("Synthetic rows did not lay out");
     long time=SystemClock.uptimeMillis();
     for(int action:new int[]{MotionEvent.ACTION_DOWN,MotionEvent.ACTION_MOVE,cancel?MotionEvent.ACTION_CANCEL:MotionEvent.ACTION_UP}){
      MotionEvent event=MotionEvent.obtain(time,SystemClock.uptimeMillis(),action,40,action==MotionEvent.ACTION_DOWN?200:380,0);gesture[0].onTouch(grip[0],event);event.recycle();
     }
    });
    if(!dropped.await(3,TimeUnit.SECONDS))throw new AssertionError("Drag did not complete");checks++;
    if(result[0]!=0||result[1]!=(cancel?0:1))throw new AssertionError(cancel?"Cancelled move committed":"Released move did not commit");checks++;
   } finally {test.runOnMainSync(()->{if(scroll[0]!=null&&scroll[0].isAttachedToWindow())windows.removeViewImmediate(scroll[0]);});}
  }
  return checks;
 }
}
