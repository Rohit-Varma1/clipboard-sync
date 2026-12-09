package com.rohitvarma.clipboard;

import android.content.Context;

/** Information layout is independent of glass material, palette and panel width. */
enum PanelLayout {
 CURRENT("current","Current layout","Large cards and visible action buttons"),
 COMPACT("compact_cards","A · Compact Cards","Short cards with one-tap copy and an action menu"),
 LIST("continuous_list","B · Continuous List","One glass surface with clean, compact rows"),
 WORKSPACE("pinned_workspace","C · Pinned Workspace","Pinned previews above your recent clips");
 static final String KEY="panel_layout";
 final String id,label,detail;
 PanelLayout(String id,String label,String detail){this.id=id;this.label=label;this.detail=detail;}
 static PanelLayout fromId(String id){
  for(PanelLayout layout:values())if(layout.id.equals(id))return layout;
  // The Apple list and Colour pins (test builds of 2026-10-24) were removed; they open as Compact Cards.
  if("apple_list".equals(id)||"colour_pins".equals(id))return COMPACT;
  return CURRENT;
 }
 static PanelLayout load(Context context){return fromId(PanelTheme.prefs(context).getString(KEY,CURRENT.id));}
 boolean concise(){return this!=CURRENT;}
 boolean rows(){return this==LIST||this==WORKSPACE;}
}
