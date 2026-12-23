package legend.game.submap.fieldparty;

import legend.core.gte.GsCOORDINATE2;
import legend.core.gte.ModelPart10;
import legend.game.Models;
import legend.game.types.Model124;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static legend.core.MathHelper.psxDegToRad;
import static legend.game.Graphics.vsyncMode_8007a3b8;

/** Holds the rear cape panels in the first key's shape during Albert's raised-arm gesture. */
final class AlbertCapeCorrection {
  private static final int KEYS=16;
  private static final int PARTS=22;
  private static final String CLIP_HASH="deaa32130e38725f41d40b81f2440d33a253128389f2e47583c4639ea31356f0";

  private record Vertex(int offset,float weight,Vector3f position,Vector3f normal) { }

  private final int hips;
  private final List<Vertex> cape=new ArrayList<>();

  static boolean matches(Model124 model){
    final var keys=model.keyframes_90;
    if(keys==null||keys.length!=KEYS||keys[0].length!=PARTS)return false;
    final var bytes=ByteBuffer.allocate(KEYS*PARTS*12).order(ByteOrder.LITTLE_ENDIAN);
    final float angleUnit=psxDegToRad(1);
    for(final var key:keys){
      for(final var part:key){
        bytes.putShort((short)Math.round(part.rotate_00.x/angleUnit));
        bytes.putShort((short)Math.round(part.rotate_00.y/angleUnit));
        bytes.putShort((short)Math.round(part.rotate_00.z/angleUnit));
        bytes.putShort((short)part.translate_06.x);
        bytes.putShort((short)part.translate_06.y);
        bytes.putShort((short)part.translate_06.z);
      }
    }
    try{
      return CLIP_HASH.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array())));
    }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
  }

  AlbertCapeCorrection(FieldPartyRigSkin rig,Model124 cue){
    hips=rig.jointIndex("Hips");
    final var reference=new Model124("Albert Cut 288 cape reference");
    reference.modelParts_00=new ModelPart10[PARTS];
    for(int i=0;i<PARTS;i++){
      reference.modelParts_00[i]=new ModelPart10();
      reference.modelParts_00[i].coord2_04=new GsCOORDINATE2();
    }
    reference.keyframes_90=cue.keyframes_90;
    Models.applyKeyframe(reference);
    final float[] skinned=new float[rig.vertexCount()*16];
    rig.apply(reference,skinned);
    final var inverse=rig.jointMapping(hips).transpose();
    final var origin=rig.jointPosition(hips);
    for(int vertex=0;vertex<rig.vertexCount();vertex++){
      final var rest=rig.sourceVertex(vertex);
      // The back of this rig is -X. Feather into the draped surface and
      // collar so the sleeves and near-shoulder cloth keep their native pose.
      final float weight=smooth((-rest.x-0.015f)/0.055f)*smooth((0.74f-rest.y)/0.12f);
      if(weight<=0f)continue;
      final int i=vertex*16;
      final var local=inverse.transform(new Vector3f(skinned[i],skinned[i+1],skinned[i+2]).sub(origin));
      final var normal=inverse.transform(new Vector3f(skinned[i+4],skinned[i+5],skinned[i+6]));
      cape.add(new Vertex(i,weight,local,normal));
    }
  }

  void apply(FieldPartyRigSkin rig,Model124 model,float[] vertices){
    final int framesPerKey=Math.round((4/vsyncMode_8007a3b8)*model.interpolationScale);
    final int subframes=Math.max(1,model.disableInterpolation_a2?framesPerKey/2:framesPerKey);
    final float phase=model.currentKeyframe_94-1f+(float)model.subFrameIndex/subframes;
    final float amount=smooth(phase/3f)*smooth((KEYS-1f-phase)/2f);
    if(amount<=0f)return;
    final var rotation=rig.jointMapping(hips);
    final var origin=rig.jointPosition(hips);
    final var position=new Vector3f();
    final var normal=new Vector3f();
    for(final var vertex:cape){
      final int i=vertex.offset();
      final float weight=vertex.weight()*amount;
      rotation.transform(vertex.position(),position).add(origin);
      vertices[i]+=(position.x-vertices[i])*weight;
      vertices[i+1]+=(position.y-vertices[i+1])*weight;
      vertices[i+2]+=(position.z-vertices[i+2])*weight;
      rotation.transform(vertex.normal(),normal);
      normal.set(vertices[i+4]+(normal.x-vertices[i+4])*weight,
        vertices[i+5]+(normal.y-vertices[i+5])*weight,vertices[i+6]+(normal.z-vertices[i+6])*weight);
      if(normal.lengthSquared()>1e-8f){
        normal.normalize();
        vertices[i+4]=normal.x;
        vertices[i+5]=normal.y;
        vertices[i+6]=normal.z;
      }
    }
  }

  private static float smooth(float value){
    final float t=Math.max(0f,Math.min(1f,value));
    return t*t*(3f-2f*t);
  }
}
