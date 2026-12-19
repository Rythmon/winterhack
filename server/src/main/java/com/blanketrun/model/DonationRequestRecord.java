package com.blanketrun.model;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.*;
@DynamoDbBean
public class DonationRequestRecord {
 private String id, locality, itemType, status, note, volunteerId, createdAt; private int quantity, donated; private Double latitude, longitude;
 @DynamoDbPartitionKey public String getId(){return id;} public void setId(String v){id=v;}
 public String getLocality(){return locality;} public void setLocality(String v){locality=v;}
 public String getItemType(){return itemType;} public void setItemType(String v){itemType=v;}
 public String getStatus(){return status;} public void setStatus(String v){status=v;}
 public String getNote(){return note;} public void setNote(String v){note=v;}
 public String getVolunteerId(){return volunteerId;} public void setVolunteerId(String v){volunteerId=v;}
 public String getCreatedAt(){return createdAt;} public void setCreatedAt(String v){createdAt=v;}
 public int getQuantity(){return quantity;} public void setQuantity(int v){quantity=v;}
 public int getDonated(){return donated;} public void setDonated(int v){donated=v;}
 public Double getLatitude(){return latitude;} public void setLatitude(Double v){latitude=v;}
 public Double getLongitude(){return longitude;} public void setLongitude(Double v){longitude=v;}
}
