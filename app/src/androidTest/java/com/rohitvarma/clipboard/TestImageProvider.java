package com.rohitvarma.clipboard;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** A single synthetic PNG in the standalone test APK; no production files can be exposed. */
public final class TestImageProvider extends ContentProvider {
 static final Uri URI=Uri.parse("content://com.rohitvarma.clipboard.test.files/test.png");
 @Override public boolean onCreate(){return true;}
 private File file(Uri uri){if(!URI.equals(uri))throw new IllegalArgumentException("Unknown fixture");return new File(getContext().getFilesDir(),"image-fixtures/test.png");}
 @Override public String getType(Uri uri){file(uri);return "image/png";}
 @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
  if(!"r".equals(mode))throw new FileNotFoundException("Read only");return ParcelFileDescriptor.open(file(uri),ParcelFileDescriptor.MODE_READ_ONLY);
 }
 @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String order){
  File file=file(uri);String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
  MatrixCursor cursor=new MatrixCursor(columns,1);Object[] values=new Object[columns.length];
  for(int i=0;i<columns.length;i++)values[i]=OpenableColumns.DISPLAY_NAME.equals(columns[i])?"test.png":OpenableColumns.SIZE.equals(columns[i])?file.length():null;
  cursor.addRow(values);return cursor;
 }
 @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
 @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new UnsupportedOperationException();}
 @Override public int delete(Uri uri,String selection,String[] args){throw new UnsupportedOperationException();}
}
