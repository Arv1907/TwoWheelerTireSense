package com.example.tiresense;

import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Connectionless TPMS_DATA decoder. No readings are emitted until frame, CRC,
 * configured MAC, and numeric sanity checks all pass.
 *
 * IMPORTANT: Pressure scaling and acceleration bit packing below reflect the
 * current TireSense assumptions. Confirm against the sensor's protocol document
 * and known-good packets before using readings for vehicle decisions.
 * CRC8 is an integrity check, NOT sender authentication.
 */
public final class TpmsAdvertisementReceiver {
 public interface Listener {
  void onReading(int wheel,float psi,float temperatureC,float accelerationG,String mac);
  void onDiagnostic(String mac,String info);
 }
 private static final int COMPANY_ID=0x004B;
 private static final int FRAME_ID=0x41;
 private static final int FRAME_LENGTH=9;
 private static final int CRC_OFFSET=7;
 private final Listener listener;
 private final String[] ids={"","","",""};

 public TpmsAdvertisementReceiver(Listener listener){
  if(listener==null)throw new IllegalArgumentException("Listener required");
  this.listener=listener;
 }

 /** Empty ID means unassigned; duplicates are not permitted. */
 public synchronized void setId(int wheel,String mac){
  if(wheel<0||wheel>=4)throw new IllegalArgumentException("Invalid wheel index");
  String id=mac==null?"":mac.trim().toUpperCase(Locale.US);
  if(!id.isEmpty()&&!id.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}"))
   throw new IllegalArgumentException("Invalid 48-bit Bluetooth MAC");
  for(int i=0;i<4;i++)if(i!=wheel&&!id.isEmpty()&&id.equals(ids[i]))
   throw new IllegalArgumentException("Duplicate MAC assignment");
  ids[wheel]=id;
 }

 public void process(ScanResult result){
  if(result==null||result.getDevice()==null)return;
  ScanRecord record=result.getScanRecord();if(record==null)return;
  byte[] frame=record.getManufacturerSpecificData(COMPANY_ID);
  if(frame==null)return;
  String mac=result.getDevice().getAddress();
  if(mac==null)return;
  mac=mac.toUpperCase(Locale.US);
  if(!mac.matches("[0-9A-F]{2}(:[0-9A-F]{2}){5}"))return;
  int wheel=-1;
  synchronized(this){for(int i=0;i<4;i++)if(mac.equals(ids[i])){wheel=i;break;}}
  // Do not decode or update wheel data for unassigned advertisers.
  if(wheel<0)return;
  if(frame.length!=FRAME_LENGTH){listener.onDiagnostic(mac,"Rejected: TPMS_DATA length");return;}
  if((frame[0]&0xff)!=FRAME_ID){listener.onDiagnostic(mac,"Rejected: frame ID");return;}
  // Protocol CRC8: poly 0x07, init 0xFF, no reflection, no final XOR;
  // for this 9-byte frame, CRC covers bytes 3,4,5,6 and is stored at byte 7.
  int received=frame[CRC_OFFSET]&0xff;
  int calculated=crc8(frame,3,4);
  if(calculated!=received){listener.onDiagnostic(mac,"Rejected: CRC8 mismatch");return;}

  // 16-bit acceleration field at [1..2], BIG ENDIAN; mask to 14 data bits.
  int accelerationWord=u16be(frame,1);
  int accelerationRaw=accelerationWord&0x3fff;
  float accelerationG=accelerationRaw/16f-20f;

  // 16-bit pressure field at [3..4], BIG ENDIAN.
  int pressureRaw=u16be(frame,3);
  float pressureKpa=100f+pressureRaw/16f; // scaling assumption: verify against spec
  float pressurePsi=pressureKpa*0.1450377377f;

  // 8-bit temperature at [5], offset -50 C (verify against spec).
  float temperatureC=(frame[5]&0xff)-50f;

  // Status byte [8] is retained for future mode/error interpretation.
  // Reject invalid or implausible readings; never clamp to a believable value.
  if(!Float.isFinite(pressurePsi)||!Float.isFinite(temperatureC)||!Float.isFinite(accelerationG)
      ||pressurePsi<0f||pressurePsi>150f
      ||temperatureC< -40f||temperatureC>125f
      ||Math.abs(accelerationG)>2000f){
   listener.onDiagnostic(mac,"Rejected: decoded values outside sanity limits");return;
  }
  listener.onReading(wheel,pressurePsi,temperatureC,accelerationG,mac);
 }

 private static int u16be(byte[] b,int offset){
  return ((b[offset]&0xff)<<8)|(b[offset+1]&0xff);
 }

 /** CRC8 poly 0x07, init 0xFF, MSB first, no final XOR. */
 public static int crc8(byte[] bytes,int offset,int length){
  if(bytes==null||offset<0||length<0||offset>bytes.length-length)
   throw new IllegalArgumentException("Invalid CRC range");
  int crc=0xff;
  for(int i=offset;i<offset+length;i++){
   crc^=bytes[i]&0xff;
   for(int bit=0;bit<8;bit++)crc=((crc&0x80)!=0)?((crc<<1)^0x07)&0xff:(crc<<1)&0xff;
  }
  return crc;
 }
}
