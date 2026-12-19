package com.blanketrun.model;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.*;
@DynamoDbBean
public class CommunityRequestRecord {
 private String id,title,address,itemType,actorId,createdAt; private int quantity,urgency; private Double latitude,longitude; private boolean fulfilled;
 @DynamoDbPartitionKey public String getId(){return id;} public void setId(String v){id=v;}
 public String getTitle(){return title;} public void setTitle(String v){title=v;} public String getAddress(){return address;} public void setAddress(String v){address=v;}
 public String getItemType(){return itemType;} public void setItemType(String v){itemType=v;} public String getActorId(){return actorId;} public void setActorId(String v){actorId=v;}
 public String getCreatedAt(){return createdAt;} public void setCreatedAt(String v){createdAt=v;} public int getQuantity(){return quantity;} public void setQuantity(int v){quantity=v;}
 public int getUrgency(){return urgency;} public void setUrgency(int v){urgency=v;} public Double getLatitude(){return latitude;} public void setLatitude(Double v){latitude=v;} public Double getLongitude(){return longitude;} public void setLongitude(Double v){longitude=v;} public boolean isFulfilled(){return fulfilled;} public void setFulfilled(boolean v){fulfilled=v;}
}
