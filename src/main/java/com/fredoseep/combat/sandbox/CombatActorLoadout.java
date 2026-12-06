package com.fredoseep.combat.sandbox;

import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.AttributeContainer;
import net.minecraft.entity.attribute.DefaultAttributeContainer;
import net.minecraft.entity.attribute.EntityAttribute;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.AbstractListTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringNbtReader;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.Identifier;
import net.minecraft.util.registry.Registry;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** Numeric attribute/equipment projection only. Does not read NBT from entities or evaluate
 * attribute values/name suppliers: those may alter lazy caches or invoke callbacks. */
public final class CombatActorLoadout {
    private CombatActorLoadout(){}
    public static Map<String,Object> capture(Entity entity){
        Map<String,Object> out=new LinkedHashMap<>();out.put("schema","fredobot-actor-loadout/2");
        if(entity instanceof LivingEntity living){
            Map<String,Object> equipment=new TreeMap<>();for(EquipmentSlot slot:EquipmentSlot.values())equipment.put(slot.name(),stack(living.getEquippedStack(slot)));out.put("equipment",equipment);
            Map<EntityAttribute,EntityAttributeInstance> custom=custom(living.getAttributes());
            DefaultAttributeContainer defaults=unique(living.getAttributes(),AttributeContainer.class,DefaultAttributeContainer.class);
            Map<EntityAttribute,EntityAttributeInstance> fallback=attributeMap(unique(defaults,DefaultAttributeContainer.class,Map.class));
            Map<String,Object> attributes=new TreeMap<>();Map<EntityAttribute,EntityAttributeInstance> effective=new LinkedHashMap<>(fallback);effective.putAll(custom);
            for(var entry:effective.entrySet()){
                EntityAttributeInstance instance=entry.getValue();Set<?> persistent=unique(instance,EntityAttributeInstance.class,Set.class);List<Object> modifiers=new ArrayList<>();
                for(EntityAttributeModifier modifier:instance.getModifiers().stream().sorted(Comparator.comparing(m->m.getId().toString())).toList())modifiers.add(Map.of("uuid",modifier.getId().toString(),"amount",modifier.getValue(),"operation",modifier.getOperation().name(),"persistent",persistent.contains(modifier),"name",ReadOnlyModifierName.capture(modifier)));
                attributes.put(Registry.ATTRIBUTE.getId(entry.getKey()).toString(),Map.of("base",instance.getBaseValue(),"custom",custom.containsKey(entry.getKey()),"modifiers",modifiers));
            }
            out.put("attributes",attributes);
        }
        if(entity instanceof PlayerEntity player){
            List<Object> inventory=new ArrayList<>();for(int i=0;i<player.inventory.size();i++)inventory.add(stack(player.inventory.getStack(i)));
            out.put("inventory",inventory);out.put("selectedSlot",player.inventory.selectedSlot);out.put("cursor",stack(player.inventory.getCursorStack()));
        }
        return Map.copyOf(out);
    }
    public static void restore(Entity entity,Map<String,Object> saved)throws Exception{
        if(!Boolean.getBoolean("fredobot.shadow.native"))throw new IllegalStateException("LOADOUT_RESTORE_REQUIRES_WORKER");
        if(!"fredobot-actor-loadout/2".equals(saved.get("schema")))throw new IllegalStateException("LOADOUT_SCHEMA_MISMATCH");
        if(entity instanceof LivingEntity living){
            Map<String,Object> equipment=map(saved.get("equipment"));if(equipment.size()!=EquipmentSlot.values().length)throw new IllegalStateException("LOADOUT_EQUIPMENT_SLOTS");
            for(EquipmentSlot slot:EquipmentSlot.values())living.equipStack(slot,restoreStack(map(equipment.get(slot.name()))));
            Map<EntityAttribute,EntityAttributeInstance> custom=custom(living.getAttributes());custom.clear();living.getAttributes().getTracked().clear();
            Map<String,Object> attributes=map(saved.get("attributes"));if(attributes.size()>256)throw new IllegalStateException("LOADOUT_ATTRIBUTE_LIMIT");
            for(var entry:attributes.entrySet()){
                EntityAttribute attribute=Registry.ATTRIBUTE.getOrEmpty(new Identifier(entry.getKey())).orElseThrow(()->new IllegalStateException("LOADOUT_UNKNOWN_ATTRIBUTE"));Map<String,Object> state=map(entry.getValue());
                if(!living.getAttributes().hasAttribute(attribute))throw new IllegalStateException("LOADOUT_ATTRIBUTE_UNAVAILABLE "+entry.getKey());
                if(!Boolean.TRUE.equals(state.get("custom")))continue;
                EntityAttributeInstance instance=living.getAttributes().getCustomInstance(attribute);if(instance==null)throw new IllegalStateException("LOADOUT_ATTRIBUTE_FACTORY_FAILED");
                instance.setBaseValue(number(state.get("base")));instance.clearModifiers();
                if(!(state.get("modifiers") instanceof List<?> modifiers) || modifiers.size()>256)throw new IllegalStateException("LOADOUT_MODIFIER_LIMIT");
                for(Object raw:modifiers){Map<String,Object> m=map(raw);EntityAttributeModifier modifier=new EntityAttributeModifier(UUID.fromString((String)m.get("uuid")),ReadOnlyModifierName.require(map(m.get("name"))),number(m.get("amount")),EntityAttributeModifier.Operation.valueOf((String)m.get("operation")));
                    if(Boolean.TRUE.equals(m.get("persistent")))instance.addPersistentModifier(modifier);else instance.addTemporaryModifier(modifier);
                }
            }
        }
        if(entity instanceof PlayerEntity player){
            if(!(saved.get("inventory") instanceof List<?> inventory) || inventory.size()!=player.inventory.size())throw new IllegalStateException("LOADOUT_INVENTORY_SIZE");
            for(int i=0;i<inventory.size();i++)player.inventory.setStack(i,restoreStack(map(inventory.get(i))));
            int selected=(int)number(saved.get("selectedSlot"));if((selected<0 || selected>=9) || number(saved.get("selectedSlot"))!=selected)throw new IllegalStateException("LOADOUT_SELECTED_SLOT");player.inventory.selectedSlot=selected;
            player.inventory.setCursorStack(restoreStack(map(saved.get("cursor"))));
        }
        if(!CombatSnapshotIO.hash(saved).equals(CombatSnapshotIO.hash(capture(entity))))throw new IllegalStateException("LOADOUT_ROUNDTRIP_MISMATCH "+entity.getUuid());
    }
    public static Map<String,Object> summary(List<?> bases){
        int equipped=0,inventory=0,attributes=0,modifiers=0;
        for(Object raw:bases){Map<String,Object> loadout=map(map(raw).get("loadout"));
            if(loadout.get("equipment") instanceof Map<?,?> slots)for(Object stack:slots.values())if(!Boolean.TRUE.equals(map(stack).get("empty")))equipped++;
            if(loadout.get("inventory") instanceof List<?> slots)for(Object stack:slots)if(!Boolean.TRUE.equals(map(stack).get("empty")))inventory++;
            if(loadout.get("attributes") instanceof Map<?,?> values){attributes+=values.size();for(Object value:values.values())modifiers+=((List<?>)map(value).get("modifiers")).size();}
        }
        return Map.of("equippedNonemptyStacks",equipped,"inventoryNonemptyStacks",inventory,"attributeEntries",attributes,"modifierEntries",modifiers);
    }
    static Map<String,Object> stack(ItemStack stack){
        if(stack.isEmpty())return Map.of("empty",true);CompoundTag tag=stack.getTag();String snbt=tag==null?"":snbt(tag,0,new int[]{0,0});
        if(snbt.length()>65536)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");
        return Map.of("item",Registry.ITEM.getId(stack.getItem()).toString(),"count",stack.getCount(),"tag",snbt);
    }
    static ItemStack restoreStack(Map<String,Object> state)throws Exception{
        if(Boolean.TRUE.equals(state.get("empty")))return ItemStack.EMPTY;
        var item=Registry.ITEM.getOrEmpty(new Identifier((String)state.get("item"))).orElseThrow(()->new IllegalStateException("LOADOUT_UNKNOWN_ITEM"));double n=number(state.get("count"));if(n<1 || n>Integer.MAX_VALUE || n!=Math.rint(n))throw new IllegalStateException("LOADOUT_ITEM_COUNT");
        ItemStack stack=new ItemStack(item,(int)n);String tag=(String)state.get("tag");if(tag==null || tag.length()>65536)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");stack.setTag(tag.isEmpty()?null:StringNbtReader.parse(tag));return stack;
    }
    private static String snbt(Tag tag,int depth,int[] count){
        if(depth>32 || ++count[0]>8192)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");
        if(tag instanceof AbstractListTag<?> array && array.size()>8192)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");
        if(tag instanceof CompoundTag compound){if(compound.getSize()>8192)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");List<String> entries=new ArrayList<>();for(String key:compound.getKeys().stream().sorted().toList()){count[1]+=key.length()+3;if(count[1]>65536)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");entries.add(StringTag.escape(key)+":"+snbt(compound.get(key),depth+1,count));}return "{"+String.join(",",entries)+"}";}
        if(tag instanceof ListTag list){List<String> entries=new ArrayList<>();for(Tag element:list)entries.add(snbt(element,depth+1,count));return "["+String.join(",",entries)+"]";}
        String value=tag.toString();count[1]+=value.length();if(count[1]>65536)throw new IllegalStateException("LOADOUT_ITEM_TAG_LIMIT");return value;
    }
    @SuppressWarnings("unchecked")private static Map<String,Object> map(Object value){if(!(value instanceof Map<?,?> m))throw new IllegalStateException("LOADOUT_DATA_MISSING");return (Map<String,Object>)m;}
    @SuppressWarnings("unchecked")private static Map<EntityAttribute,EntityAttributeInstance> attributeMap(Map<?,?> map){return (Map<EntityAttribute,EntityAttributeInstance>)map;}
    private static Map<EntityAttribute,EntityAttributeInstance> custom(AttributeContainer container){return attributeMap(unique(container,AttributeContainer.class,Map.class));}
    private static <T> T unique(Object owner,Class<?> declaring,Class<T> type){
        List<Field> fields=List.of(declaring.getDeclaredFields()).stream().filter(f->!Modifier.isStatic(f.getModifiers()) && f.getType()==type).toList();if(fields.size()!=1)throw new IllegalStateException("LOADOUT_FIELD_LAYOUT_UNSUPPORTED "+declaring.getName());
        try{Field field=fields.get(0);if(!field.trySetAccessible())throw new IllegalStateException("LOADOUT_FIELD_INACCESSIBLE");return type.cast(field.get(owner));}catch(IllegalAccessException error){throw new IllegalStateException("LOADOUT_FIELD_INACCESSIBLE",error);}
    }
    private static double number(Object value){if(!(value instanceof Number n) || !Double.isFinite(n.doubleValue()))throw new IllegalStateException("LOADOUT_NUMBER_REQUIRED");return n.doubleValue();}
}
