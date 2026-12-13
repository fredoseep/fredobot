package com.fredoseep.combat.sandbox;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.state.property.Property;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.registry.Registry;
import net.minecraft.world.BlockView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Detached native block view, NOT ServerWorld. No chunk generation, block updates, tick or
 * real-world access. Unknown terrain and block-entity queries fail instead of inventing air. */
public final class CombatShadowTerrain implements BlockView {
    private final int[] bounds;
    private final BlockState[] states;
    private final int width,depth;
    public CombatShadowTerrain(int[] bounds,BlockState[] states){
        this.bounds=bounds.clone();int count=volume(this.bounds);if(states.length!=count)throw new IllegalArgumentException("TERRAIN_CELL_COUNT");
        this.states=states.clone();for(BlockState state:this.states)if(state==null)throw new IllegalArgumentException("TERRAIN_NULL_STATE");
        width=bounds[3]-bounds[0]+1;depth=bounds[5]-bounds[2]+1;
    }
    public static Map<String,Object> describe(BlockState state){
        Identifier id=Registry.BLOCK.getId(state.getBlock());if(id==null)throw new IllegalArgumentException("TERRAIN_UNREGISTERED_BLOCK");
        Map<String,String> properties=new TreeMap<>();for(var entry:state.getEntries().entrySet())properties.put(entry.getKey().getName(),name(entry.getKey(),entry.getValue()));
        return Map.of("block",id.toString(),"properties",Map.copyOf(properties));
    }
    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> String name(Property<T> property,Object value){return property.name((T)value);}
    private static <T extends Comparable<T>> BlockState apply(BlockState state,Property<T> property,String value){
        T parsed=property.parse(value).orElseThrow(()->new IllegalArgumentException("TERRAIN_INVALID_PROPERTY_VALUE "+property.getName()+"="+value));return state.with(property,parsed);
    }
    public static CombatShadowTerrain restore(Map<String,Object> snapshot){
        if(!"Y_Z_X".equals(snapshot.get("cellOrder")))throw new IllegalArgumentException("TERRAIN_CELL_ORDER");
        if(!(snapshot.get("bounds") instanceof List<?> values) || values.size()!=6)throw new IllegalArgumentException("TERRAIN_BOUNDS");
        int[] bounds=new int[6];for(int i=0;i<6;i++)bounds[i]=integer(values.get(i));int count=volume(bounds);
        if(!(snapshot.get("terrainPalette") instanceof List<?> palette) || palette.isEmpty() || palette.size()>4096 || !(snapshot.get("cells") instanceof List<?> cells) || cells.size()!=count)throw new IllegalArgumentException("TERRAIN_PALETTE_OR_CELL_COUNT");
        List<BlockState> decoded=new ArrayList<>();
        for(Object entry:palette){
            if(!(entry instanceof Map<?,?> descriptor) || !(descriptor.get("block") instanceof String id) || !(descriptor.get("properties") instanceof Map<?,?> properties))throw new IllegalArgumentException("TERRAIN_INVALID_STATE_DESCRIPTOR");
            Block block=Registry.BLOCK.getOrEmpty(new Identifier(id)).orElseThrow(()->new IllegalArgumentException("TERRAIN_UNKNOWN_BLOCK "+id));
            BlockState state=block.getDefaultState();if(properties.size()!=state.getEntries().size())throw new IllegalArgumentException("TERRAIN_INCOMPLETE_PROPERTIES "+id);
            for(var property:properties.entrySet()){
                if(!(property.getKey() instanceof String key) || !(property.getValue() instanceof String value))throw new IllegalArgumentException("TERRAIN_INVALID_PROPERTY");
                Property<?> definition=block.getStateManager().getProperty(key);if(definition==null)throw new IllegalArgumentException("TERRAIN_UNKNOWN_PROPERTY "+id+"/"+key);state=apply(state,definition,value);
            }
            // A defaulted registry or partial state must not silently accept a mismatched block.
            if(!describe(state).equals(descriptor))throw new IllegalArgumentException("TERRAIN_STATE_ROUND_TRIP "+id);decoded.add(state);
        }
        BlockState[] states=new BlockState[count];for(int i=0;i<count;i++){
            int id=integer(cells.get(i));if(id<0 || id>=decoded.size())throw new IllegalArgumentException("TERRAIN_PALETTE_INDEX");states[i]=decoded.get(id);
        }
        return new CombatShadowTerrain(bounds,states);
    }
    private static int integer(Object value){
        if(!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue()!=n.intValue())throw new IllegalArgumentException("TERRAIN_INTEGER_REQUIRED");return n.intValue();
    }
    private static int volume(int[] b){
        if(b.length!=6 || b[0]<-30000000 || b[3]>30000000 || b[2]<-30000000 || b[5]>30000000 || b[1]<0 || b[4]>255)throw new IllegalArgumentException("TERRAIN_BOUNDS");
        long count=1;for(int i=0;i<3;i++){long size=(long)b[i+3]-b[i]+1;if(size<1 || size>65536)throw new IllegalArgumentException("TERRAIN_BOUNDS");count*=size;if(count>65536)throw new IllegalArgumentException("TERRAIN_VOLUME_LIMIT");}return (int)count;
    }
    private int index(BlockPos p){
        int x=p.getX(),y=p.getY(),z=p.getZ();if(x<bounds[0] || x>bounds[3] || y<bounds[1] || y>bounds[4] || z<bounds[2] || z>bounds[5])throw new IllegalStateException("TERRAIN_OUTSIDE_SNAPSHOT "+x+","+y+","+z);
        return ((y-bounds[1])*depth+z-bounds[2])*width+x-bounds[0];
    }
    @Override public BlockState getBlockState(BlockPos pos){return states[index(pos)];}
    @Override public FluidState getFluidState(BlockPos pos){return getBlockState(pos).getFluidState();}
    @Override public BlockEntity getBlockEntity(BlockPos pos){index(pos);throw new IllegalStateException("TERRAIN_BLOCK_ENTITY_QUERY_UNSUPPORTED");}
    @Override public int getHeight(){return 256;}
    @Override public int getMaxLightLevel(){return 15;}
    CombatShadowTerrain passageFixture(){
        var cells=states.clone();
        for(int x=-1;x<=3;x++)for(int y=4;y<=6;y++)for(int z:new int[]{-1,1})
            cells[index(new BlockPos(x,y,z))]=Blocks.STONE.getDefaultState();
        return new CombatShadowTerrain(bounds,cells);
    }

    public int[] bounds(){return bounds.clone();}
    public Map<String,Object> fingerprint(){return fingerprint(this);}
    public Map<String,Object> fingerprint(BlockView collisionView){
        List<Object> blocks=new ArrayList<>(),fluids=new ArrayList<>(),collisions=new ArrayList<>();int nonempty=0;
        for(int i=0;i<states.length;i++){
            BlockState state=states[i];blocks.add(describe(state));FluidState fluid=state.getFluidState();
            if(!fluid.isEmpty()){
                Map<String,String> properties=new TreeMap<>();for(var entry:fluid.getEntries().entrySet())properties.put(entry.getKey().getName(),name(entry.getKey(),entry.getValue()));
                fluids.add(Map.of("index",i,"fluid",Registry.FLUID.getId(fluid.getFluid()).toString(),"properties",Map.copyOf(properties)));
            }
        }
        // One-cell margins are not scored: native shapes may query immediate neighbours.
        // Further unknown queries still fail, including at the physical build-height boundary.
        for(int y=bounds[1]+1;y<bounds[4];y++)for(int z=bounds[2]+1;z<bounds[5];z++)for(int x=bounds[0]+1;x<bounds[3];x++){
            BlockPos pos=new BlockPos(x,y,z);List<List<Double>> boxes=new ArrayList<>();
            for(Box box:getBlockState(pos).getCollisionShape(collisionView,pos).getBoundingBoxes())boxes.add(List.of(box.minX,box.minY,box.minZ,box.maxX,box.maxY,box.maxZ));
            boxes.sort((a,b)->{for(int i=0;i<6;i++){int c=Double.compare(a.get(i),b.get(i));if(c!=0)return c;}return 0;});
            if(!boxes.isEmpty())nonempty++;collisions.add(Map.of("index",index(pos),"boxes",List.copyOf(boxes)));
        }
        if(collisions.isEmpty())throw new IllegalArgumentException("TERRAIN_NO_COLLISION_INTERIOR");
        return Map.ofEntries(Map.entry("schema","fredobot-shadow-terrain/1"),Map.entry("cellCount",states.length),Map.entry("sampledCells",collisions.size()),
                Map.entry("nonemptyCollisionCells",nonempty),Map.entry("blockStatesHash",CombatSnapshotIO.hash(Map.of("states",blocks))),
                Map.entry("fluidStatesHash",CombatSnapshotIO.hash(Map.of("fluids",fluids))),Map.entry("collisionHash",CombatSnapshotIO.hash(Map.of("collisions",collisions))),
                Map.entry("entityContext","ABSENT"),Map.entry("boundaryPolicy","REJECT_UNKNOWN"),Map.entry("boundaryMargin",1),Map.entry("blockViewOnly",true));
    }
}
