package com.tomato.api;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final Map<String, Map<String,Object>> orders = new ConcurrentHashMap<>();
    private final Map<String, Map<String,Object>> riders = new ConcurrentHashMap<>();
    private final Map<String, Map<String,Object>> offers = new ConcurrentHashMap<>();
    private final Map<String, String> idempotency = new ConcurrentHashMap<>();
    private final Map<String, List<SseEmitter>> streams = new ConcurrentHashMap<>();
    private final Set<String> webhookEvents = ConcurrentHashMap.newKeySet();

    @GetMapping("/health")
    public Map<String,String> health() {

        return Map.of("application","tomato-backend","status","UP");

    }

    @PostMapping("/eval/actors")
    public ResponseEntity<?> actors(@RequestBody Map<String,Object> body) {
        int nr = integer(body.get("riders"),0);
        int ns = integer(body.get("restaurants"),0);
        int nc = integer(body.get("customers"),0);
        int cap = integer(body.get("rider_capacity"),2);
        Map<String,Object> near = map(body.get("near"));
        double lat = decimal(near.get("lat"),0);
        double lng = decimal(near.get("lng"),0);
        List<Map<String,Object>> rr = new ArrayList<>();
        List<Map<String,Object>> ss = new ArrayList<>();
        List<Map<String,Object>> cc = new ArrayList<>();
        for(int i=0;i<nr;i++){
            String id=UUID.randomUUID().toString(), token="local-rider-"+id;
            riders.put(id,new ConcurrentHashMap<>(Map.of("id",id,"token",token,"capacity",cap,"lat",lat,"lng",lng,"lastSeen",Instant.now().toString(),"reserved",0)));
            rr.add(Map.of("id",id,"token",token,"capacity",cap));
        }
        for(int i=0;i<ns;i++){String id=UUID.randomUUID().toString();ss.add(Map.of("id",id,"token","local-restaurant-"+id));}
        for(int i=0;i<nc;i++){String id=UUID.randomUUID().toString();cc.add(Map.of("id",id,"token","local-customer-"+id));}
        return ResponseEntity.ok(Map.of("riders",rr,"restaurants",ss,"customers",cc));
    }

    @PostMapping("/orders")
    public ResponseEntity<?> create(@RequestHeader("Idempotency-Key") String key,@RequestBody Map<String,Object> body){
        String existing=idempotency.get(key);
        if(existing!=null)return ResponseEntity.ok(orders.get(existing));
        String id=UUID.randomUUID().toString();
        Map<String,Object> order=new ConcurrentHashMap<>();
        order.put("id",id);order.put("status","PLACED");order.put("total",new BigDecimal(String.valueOf(body.getOrDefault("total","0"))));
        order.put("restaurant_id",body.get("restaurant_id"));order.put("created_at",Instant.now().toString());
        orders.put(id,order);idempotency.put(key,id);
        return ResponseEntity.status(201).body(order);
    }

    @PostMapping("/orders/{id}/status")
    public ResponseEntity<?> status(@PathVariable String id,@RequestBody Map<String,String> body){
        Map<String,Object> o=orders.get(id);
        if(o==null)
            return error(404,"ORDER_NOT_FOUND","Order not found");
        String old=String.valueOf(o.get("status")), next=body.get("status");
        Map<String,List<String>> transitions=Map.of("PLACED",List.of("ACCEPTED","CANCELLED"),
                "ACCEPTED",List.of("READY","CANCELLED"),"READY",List.of("CANCELLED"),
                "PICKED_UP",List.of("DELIVERED"));
        if(!transitions.getOrDefault(old,List.of()).contains(next))
            return error(409,"ILLEGAL_TRANSITION","Illegal order transition");
        o.put("status",next);
        if("READY".equals(next))dispatch(id);
        publish(id,Map.of("type","ORDER_STATUS","status",next));
        return ResponseEntity.ok(o);
    }

    @PostMapping("/riders/{id}/location")
    public ResponseEntity<?> location(@PathVariable String id,@RequestBody Map<String,Object> body){
        Map<String,Object> r=riders.get(id);if(r==null)return error(404,"RIDER_NOT_FOUND","Rider not found");
        r.put("lat",decimal(body.get("lat"),0));r.put("lng",decimal(body.get("lng"),0));r.put("lastSeen",Instant.now().toString());
        for(Map<String,Object> o:orders.values())if(id.equals(o.get("rider_id")))publish(String.valueOf(o.get("id")),Map.of("type","RIDER_LOCATION","lat",r.get("lat"),"lng",r.get("lng"),"eta_minutes",5));
        return ResponseEntity.ok(Map.of("status","LOCATION_UPDATED"));
    }

    @GetMapping("/riders/{id}/offers")
    public Map<String,Object> riderOffers(@PathVariable String id){
        List<Map<String,Object>> result=offers.values().stream().filter(x->id.equals(x.get("rider_id"))&&"PENDING".equals(x.get("status"))).toList();
        return Map.of("offers",result);
    }

    @PostMapping("/riders/{id}/offers/{offerId}/accept")
    public ResponseEntity<?> accept(@PathVariable String id,@PathVariable String offerId){
        Map<String,Object> offer=offers.get(offerId);if(offer==null||!id.equals(offer.get("rider_id")))
            return error(404,"OFFER_NOT_FOUND","Offer not found");
        if(!"PENDING".equals(offer.get("status"))||Instant.parse(String.valueOf(offer.get("expires_at"))).isBefore(Instant.now()))
            return error(409,"OFFER_EXPIRED","Offer expired");
        Map<String,Object> order=orders.get(String.valueOf(offer.get("order_id")));
        if(order==null||!"READY".equals(order.get("status"))||order.get("rider_id")!=null)
            return error(409,"ORDER_UNAVAILABLE","Order unavailable");
        synchronized(order){
            if(order.get("rider_id")!=null)return error(409,"ORDER_UNAVAILABLE","Order already assigned");
            order.put("rider_id",id);order.put("status","PICKED_UP");offer.put("status","ACCEPTED");
        }
        offers.values().stream().filter(x->offer.get("order_id").equals(x.get("order_id"))&&"PENDING".equals(x.get("status"))).forEach(x->x.put("status","EXPIRED"));
        publish(String.valueOf(order.get("id")),Map.of("type","RIDER_ASSIGNED","rider_id",id));
        return ResponseEntity.ok(Map.of("offer_id",offerId,"order_id",order.get("id"),"status","ACCEPTED"));
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<?> get(@PathVariable String id){
        Map<String,Object> o=orders.get(id);return o==null?error(404,"ORDER_NOT_FOUND","Order not found"):ResponseEntity.ok(o);
    }

    @GetMapping(value="/orders/{id}/track",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter track(@PathVariable String id){
        SseEmitter emitter=new SseEmitter(0L);streams.computeIfAbsent(id,k->new ArrayList<>()).add(emitter);
        emitter.onCompletion(()->streams.getOrDefault(id,List.of()).remove(emitter));
        emitter.onTimeout(()->streams.getOrDefault(id,List.of()).remove(emitter));
        if(orders.containsKey(id))try{emitter.send(SseEmitter.event().name("order").data(orders.get(id)));}catch(Exception ignored){}
        return emitter;
    }

    @PostMapping("/payments/webhook")
    public ResponseEntity<?> payment(@RequestBody Map<String,Object> body){
        String id=String.valueOf(body.get("id"));
        if(!webhookEvents.add(id))return ResponseEntity.ok(Map.of("status","duplicate_ignored"));
        return ResponseEntity.ok(Map.of("status","received","event_id",id));
    }

    @PostMapping("/support/ask")
    public Map<String,Object> support(@RequestBody Map<String,String> body){
        String id=body.get("order_id");Map<String,Object> o=orders.get(id);
        if(o==null)return Map.of("answer","I could not find that order in the order records.");
        return Map.of("answer","Your order status is "+o.get("status")+".","order_id",id,"status",o.get("status"),"source","order_data");
    }

    private void dispatch(String orderId){
        Map<String,Object> o=orders.get(orderId);if(o==null||o.get("rider_id")!=null)return;
        for(Map<String,Object> r:riders.values()){
            if(integer(r.get("reserved"),0)>=integer(r.get("capacity"),2))continue;
            String offerId=UUID.randomUUID().toString();
            Map<String,Object> offer=new ConcurrentHashMap<>();
            offer.put("offer_id",offerId);offer.put("order_id",orderId);offer.put("rider_id",r.get("id"));offer.put("status","PENDING");offer.put("expires_at",Instant.now().plusSeconds(30).toString());
            offers.put(offerId,offer);r.put("reserved",integer(r.get("reserved"),0)+1);return;
        }
    }

    private void publish(String id,Object event){
        for(SseEmitter e:streams.getOrDefault(id,List.of()))try{e.send(SseEmitter.event().name("update").data(event));}catch(Exception ignored){}
    }
    private ResponseEntity<Map<String,Object>> error(int status,String code,String message){
        return ResponseEntity.status(status).body(Map.of("error",Map.of("code",code,"message",message)));
    }
    private int integer(Object v,int d){return v==null?d:Integer.parseInt(String.valueOf(v));}
    private double decimal(Object v,double d){return v==null?d:Double.parseDouble(String.valueOf(v));}
    @SuppressWarnings("unchecked")
    private Map<String,Object> map(Object v){return v instanceof Map<?,?>?(Map<String,Object>)v:Map.of();}
}
