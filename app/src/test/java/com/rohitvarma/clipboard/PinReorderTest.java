package com.rohitvarma.clipboard;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class PinReorderTest {
 @Test public void nothingChangedMeanwhileKeepsTheDropPlace() {
  List<Long> pins=List.of(1L,2L,3L,4L);
  for(int to=0;to<4;to++)for(long id:pins)assertEquals(to,PinReorder.place(pins,id,to,pins));
 }
 @Test public void aPinArrivingDuringTheDragDoesNotShiftTheDrop() {
  // 4 dropped under 1 while 9 arrived on top: it stays under 1.
  assertEquals(2,PinReorder.place(List.of(1L,2L,3L,4L),4,1,List.of(9L,1L,2L,3L,4L)));
  // Dropped on top: on top of the new pin too.
  assertEquals(0,PinReorder.place(List.of(1L,2L,3L,4L),4,0,List.of(9L,1L,2L,3L,4L)));
  // Dropped last.
  assertEquals(4,PinReorder.place(List.of(1L,2L,3L,4L),1,3,List.of(9L,1L,2L,3L,4L)));
 }
 @Test public void anUnpinnedNeighbourHandsOverToTheNextOneAbove() {
  assertEquals(1,PinReorder.place(List.of(1L,2L,3L,4L),4,2,List.of(1L,3L,4L)));
  assertEquals(0,PinReorder.place(List.of(1L,2L,3L),3,1,List.of(2L,3L)));
 }
}
