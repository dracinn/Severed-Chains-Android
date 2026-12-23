package legend.game.submap;

import legend.game.devbridge.NativeAssetIdentity;
import legend.game.scripting.ScriptFile;
import legend.game.types.CContainer;
import legend.game.types.TmdAnimationFile;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public class SubmapObject {
  public ScriptFile script;
  public CContainer model;
  public final List<TmdAnimationFile> animations = new ArrayList<>();
  public Function<String, SubmapObject210> constructor = SubmapObject210::new;

  CContainer nativeActorContainer;
  boolean nativeNpcReserved;
  boolean nativeNpcTimVerified;
  ScriptFile nativePlacementScript;
  String nativePlacementScriptSha;
  public NativeAssetIdentity.Source nativeActorModel;
  public NativeAssetIdentity.Source nativeActorTexture;
  public String nativeActorLayout;
  public String[] nativeActorAnimations;

  public boolean hasRetailActorModel() {
    return this.nativeActorModel != null && this.model == this.nativeActorContainer;
  }
}
