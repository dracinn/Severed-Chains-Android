package legend.game.submap.dartfield;

import legend.game.unpacker.DevelopmentAssetSource;
import legend.game.release.ReleaseRuntime;

import legend.game.combat.hd.UserFieldReplacement;
import legend.game.modding.events.submap.SubmapLoadEvent;
import legend.game.modding.events.RenderEvent;
import legend.game.modding.events.engine.EngineStateChangeEvent;
import legend.game.scripting.ScriptLifecycleEvent;
import legend.game.submap.RetailSubmap;
import legend.game.submap.SMap;
import legend.game.submap.SubmapObject210;
import legend.game.tmd.TmdObjTable1c;
import legend.game.types.CContainer;
import legend.game.types.Model124;
import legend.game.unpacker.FileData;
import org.legendofdragoon.modloader.Mod;
import org.legendofdragoon.modloader.events.EventListener;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

import static legend.core.GameEngine.*;
import static legend.game.EngineStates.currentEngineState_8004dd04;
import static legend.game.scripting.ScriptState.*;

/** Opt-in field integration through existing load/script lifecycle events. */
@Mod(id="dart_field_hd_probe",version="^3.0.0")
public final class DartFieldMod {
  public static volatile boolean enabled=true;
  public static volatile long created,deleted,fullFrames,swordFrames,visibilityFallbacks,identityRejections;
  public static volatile long importedCreated,importedDeleted,importedFrames,importedCorrectionsApplied;
  /** Sword-equipped field form (725/66) of the imported package: bodies created and deleted, frames drawn with the native sword. */
  public static volatile long importedSwordCreated,importedSwordDeleted,importedSwordFrames;
  /** Diagnostic handle to the most recently created imported body (sword attachment offsets); cleared when that body is deleted. */
  public static volatile ImportedDartFieldModel lastImportedModel;
  public static volatile String lastImportedPackageId;
  /** Built-in V3 Dart ({@link DartV3Field}): bodies created and deleted, frames drawn, and the same for forms carrying the native sword. */
  public static volatile long v3Created,v3Deleted,v3Frames,v3SwordCreated,v3SwordDeleted,v3SwordFrames;
  public static volatile ImportedDartFieldModel lastV3Model;
  private static java.util.Map<String,String> globalFormsCache;
  /** Opt-in global canonical Dart matching (-Ddartfield.globalMatch=true): matches all verified Dart field layouts across any cut by full SHA-256 canonical TMD geometry fingerprint and part count. Legacy per-cut gating remains unchanged when false. */
  public static boolean isGlobalMatch(){return Boolean.getBoolean("dartfield.globalMatch");}
  public record GlobalVariant(String name,String relativePath,String canonicalSha,String bodySha,String assetProp,boolean sword,int partCount){}
  private static Path globalVariantsRoot;
  private static java.util.Map<String,GlobalVariant> globalVariantsCache;
  /** Builds the full TMD geometry fingerprint -> GlobalVariant table from canonical native files verified by full 64-hex SHA-256. */
  public static synchronized java.util.Map<String,GlobalVariant> globalVariants(Path readOnlyFiles){
    Path normalized=readOnlyFiles.toAbsolutePath().normalize();
    if(globalVariantsCache!=null&&normalized.equals(globalVariantsRoot))return globalVariantsCache;
    var map=new java.util.LinkedHashMap<String,GlobalVariant>();
    Object[][] defs={
      {"native","SECT/DRGN21.BIN/725/0",DartFieldModel.NATIVE_SHA,DartFieldModel.NATIVE_SHA,"dartfield.assetDir",false},
      {"sword","SECT/DRGN21.BIN/725/66",DartFieldSword.NATIVE_SHA,DartFieldModel.NATIVE_SHA,"dartfield.assetDir",true},
      {"detailed","SECT/DRGN21.BIN/20/0",DartFieldModel.DETAILED_SHA,DartFieldModel.DETAILED_SHA,"dartfield.detailedAssetDir",false},
      {"low","SECT/DRGN21.BIN/50/0",DartFieldModel.LOW_DETAIL_SHA,DartFieldModel.LOW_DETAIL_SHA,"dartfield.lowDetailAssetDir",false},
      {"cut12","SECT/DRGN21.BIN/41/0",DartFieldModel.CUT12_SHA,DartFieldModel.CUT12_SHA,"dartfield.cut12AssetDir",false},
      {"cut112","SECT/DRGN21.BIN/341/0",DartFieldModel.CUT112_SHA,DartFieldModel.CUT112_SHA,"dartfield.cut112AssetDir",true},
      {"cut227","SECT/DRGN22.BIN/686/0",DartFieldModel.CUT227_SHA,DartFieldModel.CUT227_SHA,"dartfield.cut227AssetDir",false},
      {"cut460","SECT/DRGN23.BIN/395/0",DartFieldModel.CUT460_SHA,DartFieldModel.CUT460_SHA,"dartfield.cut460AssetDir",false},
      {"ax","SECT/DRGN21.BIN/128/33",DartFieldModel.AX_SHA,DartFieldModel.AX_SHA,"dartfield.axAssetDir",false}
    };
    for(var d:defs){
      String name=(String)d[0],rel=(String)d[1],canonSha=(String)d[2],bodySha=(String)d[3],prop=(String)d[4];
      boolean sword=(boolean)d[5];
      try{
        var p=normalized.resolve(rel);
        if(!Files.exists(p)||!DartFieldModel.hash(p).equals(canonSha))continue;
        var tables=new CContainer("Dart global "+name,new FileData(Files.readAllBytes(p))).tmdPtr_00.tmd.objTable;
        map.put(fingerprint(tables),new GlobalVariant(name,rel,canonSha,bodySha,prop,sword,tables.length));
      }catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).warn("Dart global variant {} unavailable: {}",name,e.toString());}
    }
    globalVariantsRoot=normalized;
    globalVariantsCache=java.util.Collections.unmodifiableMap(map);
    return globalVariantsCache;
  }
  /** Dart's armed forms are separate native models that many cuts carry: the sword form bc8f23c5 (37 cuts) and the cut 112 variant 3a5fb7e5 (25 cuts). Their canonical files are hash-checked and their geometry fingerprints recognise them in every cut of the plan, so no per-cut file list is needed. */
  private static synchronized java.util.Map<String,String> globalForms(){
    if(globalFormsCache!=null)return globalFormsCache;
    globalFormsCache=new java.util.HashMap<>();var root=DevelopmentAssetSource.fieldRoot();
    try{
      var sw=root.resolve("SECT/DRGN21.BIN/725/66");if(DartFieldModel.hash(sw).equals(DartFieldSword.NATIVE_SHA))globalFormsCache.put(fingerprint(new CContainer("Dart sword form",new FileData(Files.readAllBytes(sw))).tmdPtr_00.tmd.objTable),"sword");
      var c112=root.resolve("SECT/DRGN21.BIN/341/0");if(DartFieldModel.hash(c112).equals(DartFieldModel.CUT112_SHA))globalFormsCache.put(fingerprint(new CContainer("Dart cut 112 form",new FileData(Files.readAllBytes(c112))).tmdPtr_00.tmd.objTable),"cut112");
    }catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).warn("Dart armed-form files unavailable: {}",e.toString());}
    return globalFormsCache;
  }
  /** Opt-in sword-form model file for a cut: -Ddartfield.swordFiles=30=165,725=66 (cut=file in the cut bank). Dart is then HD in the sword form too (body + sword prop). */
  static String swordFile(int cut){for(var e:System.getProperty("dartfield.swordFiles","").split(","))if(e.startsWith(cut+"="))return e.substring(e.indexOf('=')+1);return null;}
  public static volatile long lastSkinNanos,lastUploadNanos;
  public static volatile long axFrames;
  /** {@code importedForm} is the field family form an active imported package replaces here, or null. */
  private record Target(TmdObjTable1c[] tables,boolean sword,Path assets,String bodySha,legend.game.combat.hd.FieldFamilyCatalog.Form importedForm,legend.game.combat.hd.FieldFamilyCatalog.Form builtinForm) {
    Target(TmdObjTable1c[] tables,boolean sword,Path assets,String bodySha){this(tables,sword,assets,bodySha,null,null);}
  }
  private static final class Entry {
    final SubmapObject210 owner;final Target target;final DartFieldModel mesh;final ImportedDartFieldModel importedMesh;
    long visibility;boolean replacing,wasHd;
    Entry(SubmapObject210 owner,Target target,DartFieldModel mesh){this.owner=owner;this.target=target;this.mesh=mesh;this.importedMesh=null;}
    Entry(SubmapObject210 owner,Target target,ImportedDartFieldModel importedMesh){this.owner=owner;this.target=target;this.mesh=null;this.importedMesh=importedMesh;}
  }
  private final Map<Integer,Entry> entries=new HashMap<>();
  private final List<Target> targets=new ArrayList<>();
  private final java.util.Set<String> maskLogged=new java.util.HashSet<>();
  private final Set<Target> failed=Collections.newSetFromMap(new IdentityHashMap<>());
  private final Set<Target> importedFailed=Collections.newSetFromMap(new IdentityHashMap<>());
  private ImportedFieldPackage importedPackage;
  private boolean importedPackageChecked;
  private SMap smap;
  private static DartFieldMod active;
  /** The other eight characters' imported field bodies. */
  private final ImportedPartyFieldDraw party=new ImportedPartyFieldDraw();
  public DartFieldMod(){
    // Native return-to-title reboots mods without script deallocation events.
    // Dispose the previous manager before the event bus replaces its listeners.
    if(active!=null){active.clear();active.party.clear();}active=this;
    if(ReleaseRuntime.fieldReplacement()!=null||!ReleaseRuntime.partyFieldReplacements().isEmpty()||System.getProperty(UserFieldReplacement.OPT_IN_PROPERTY)!=null||isGlobalMatch()||System.getProperty(DartV3Field.PROPERTY)!=null||System.getProperty("dartfield.assetDir")!=null||System.getProperty("dartfield.cut12AssetDir")!=null||System.getProperty("dartfield.lowDetailAssetDir")!=null||System.getProperty("dartfield.detailedAssetDir")!=null||System.getProperty("dartfield.cut227AssetDir")!=null||System.getProperty("dartfield.cut112AssetDir")!=null||System.getProperty("dartfield.cut113AssetDir")!=null||System.getProperty("dartfield.cut460AssetDir")!=null||System.getProperty("dartfield.cut462AssetDir")!=null||System.getProperty("dartfield.cut459AssetDir")!=null||System.getProperty("dartfield.cut457AssetDir")!=null||System.getProperty("dartfield.cut11AssetDir")!=null||System.getProperty("dartfield.cut13AssetDir")!=null||System.getProperty("dartfield.cut14AssetDir")!=null||System.getProperty("dartfield.cut17AssetDir")!=null||System.getProperty("dartfield.cut22AssetDir")!=null||System.getProperty("dartfield.cut38AssetDir")!=null||System.getProperty("dartfield.cut39AssetDir")!=null||System.getProperty("dartfield.cut40AssetDir")!=null||System.getProperty("dartfield.cut42AssetDir")!=null||System.getProperty("dartfield.axAssetDir")!=null||System.getProperty("dartfield.cut43AssetDir")!=null)EVENTS.register(this);
  }

  private ImportedFieldPackage activeImportedPackage() {
    if(!importedPackageChecked) {
      importedPackageChecked=true;
      importedPackage=ImportedFieldPackage.forLaunch();
    }
    return importedPackage;
  }
  @EventListener public void rendering(RenderEvent event) {
    party.rendering();
    if(smap==null)return;
    boolean leaving=currentEngineState_8004dd04!=smap||switch(smap.smapLoadingStage_800cb430) {
      case TRANSITION_TO_ENGINE_STATE_18,TRANSITION_TO_COMBAT_19,TRANSITION_TO_TITLE_20,TRANSITION_TO_FMV_21 -> true;
      default -> false;
    };
    if(leaving){clear();targets.clear();smap=null;}
  }
  @EventListener public void stateChanged(EngineStateChangeEvent event) {
    party.stateChanged(event.engineState);
    if(smap!=null&&event.engineState!=smap){clear();targets.clear();smap=null;}
  }

  public static String fingerprint(TmdObjTable1c[] tables) throws Exception {
    var digest=MessageDigest.getInstance("SHA-256");var b=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
    java.util.function.IntConsumer integer=value->{b.clear();b.putInt(value);digest.update(b.array());};
    integer.accept(tables.length);
    for(var table:tables) {
      integer.accept(table.n_primitive_14);integer.accept(table.n_vert_04);integer.accept(table.n_normal_0c);integer.accept(table.scale_18);
      for(var vectors:new org.joml.Vector3f[][]{table.vert_top_00,table.normal_top_08})for(var v:vectors) {
        integer.accept(Float.floatToIntBits(v.x));integer.accept(Float.floatToIntBits(v.y));integer.accept(Float.floatToIntBits(v.z));
      }
    }
    return HexFormat.of().formatHex(digest.digest());
  }
  public static boolean sameTables(Model124 model,TmdObjTable1c[] tables) {
    if(model.modelParts_00.length!=tables.length)return false;
    for(int i=0;i<tables.length;i++)if(model.modelParts_00[i].tmd_08!=tables[i])return false;
    return true;
  }
  private static boolean cut39Eligible() {
    return Boolean.getBoolean("dartfield.cut39")
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==3
      &&legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags1_13c.get(0xc9);
  }
  private static boolean cut43Eligible() {
    return Boolean.getBoolean("dartfield.cut43AfterTree")
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==6
      &&legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags1_13c.get(0xd0);
  }

  @EventListener public void loaded(SubmapLoadEvent event) {
    party.loaded(event.getEngineState());
    clear();targets.clear();failed.clear();importedFailed.clear();smap=null;
    if(!(event.getSubmap() instanceof RetailSubmap retail))return;
    if(isGlobalMatch()) {
      loadGlobal(event, retail);
      return;
    }
    boolean later=Boolean.getBoolean("dartfield.laterMaps")&&(retail.cut==15||retail.cut==16||retail.cut==18||retail.cut==19);
    boolean cut460=Boolean.getBoolean("dartfield.cut460")&&retail.cut==460;
    boolean cut457=Boolean.getBoolean("dartfield.cut457")&&retail.cut==457;
    boolean cut459=Boolean.getBoolean("dartfield.cut459")&&retail.cut==459;
    boolean cut462=Boolean.getBoolean("dartfield.cut462")&&retail.cut==462;
    boolean cut461=Boolean.getBoolean("dartfield.cut461")&&retail.cut==461;
    boolean cut113=Boolean.getBoolean("dartfield.cut113")&&retail.cut==113;
    boolean cut112=Boolean.getBoolean("dartfield.cut112")&&retail.cut==112;
    boolean cut114=Boolean.getBoolean("dartfield.cut114")&&retail.cut==114; // Fire Bird scene: native Dart 0e4d55fa (DRGN21/347 file 0), body bind = dartfield.assetDir
    boolean cut116=Boolean.getBoolean("dartfield.cut116")&&retail.cut==116; // cut 116: native Dart 0e4d55fa (DRGN21/353 file 0), body bind = dartfield.assetDir
    boolean cut117=Boolean.getBoolean("dartfield.cut117")&&retail.cut==117; // cut 117: native Dart 0e4d55fa (DRGN21/356 file 0), body bind = dartfield.assetDir
    boolean cut118=Boolean.getBoolean("dartfield.cut118")&&retail.cut==118; // cut 118: Dart low-detail 16de3822 (DRGN21/359 file 0, dartfield.lowDetailAssetDir) plus a second native Dart 0e4d55fa (file 165, dartfield.assetDir)
    boolean cut119=Boolean.getBoolean("dartfield.cut119")&&retail.cut==119; // cut 119: native Dart 0e4d55fa (DRGN21/362 file 0), body bind = dartfield.assetDir
    boolean cut120=Boolean.getBoolean("dartfield.cut120")&&retail.cut==120; // cut 120 (Virage room): native Dart 0e4d55fa (DRGN21/365 file 0), body bind = dartfield.assetDir
    boolean listDetailed=inCuts("dartfield.detailedCuts",retail.cut),listNative=inCuts("dartfield.nativeCuts",retail.cut),listCut12=inCuts("dartfield.cut12Cuts",retail.cut),listLow=inCuts("dartfield.lowDetailCuts",retail.cut); // generic cut lists (DRGN21 bank 3*cut+5): detailed Dart c98e332e (detailedAssetDir) / plain native Dart 0e4d55fa (assetDir)
    boolean cut122=Boolean.getBoolean("dartfield.cut122")&&retail.cut==122; // cut 122: native Dart 0e4d55fa (DRGN21/371 file 0), body bind = dartfield.assetDir
    boolean cut123=Boolean.getBoolean("dartfield.cut123")&&retail.cut==123; // cut 123: native Dart 0e4d55fa (DRGN21/374 file 0), body bind = dartfield.assetDir
    boolean cut121=Boolean.getBoolean("dartfield.cut121")&&retail.cut==121; // cut 121 (Fire Bird room): Dart is the cut-12 body 157d382c (DRGN21/368 file 0), body bind = dartfield.cut12AssetDir
    boolean cut227=Boolean.getBoolean("dartfield.cut227")&&retail.cut==227;
    boolean bale=Boolean.getBoolean("dartfield.bale")&&retail.cut==93;
    boolean forest7=Boolean.getBoolean("dartfield.forest7")&&retail.cut==7;
    boolean cut9=Boolean.getBoolean("dartfield.cut9")&&retail.cut==9;
    boolean cut11=Boolean.getBoolean("dartfield.cut11")&&retail.cut==11;
    // Audited13/0 phase0 only: flag42 advances native controller45/0 to phase1.
    boolean cut13=Boolean.getBoolean("dartfield.cut13")&&retail.cut==13
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==0
      &&!legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x42);
    // Audited14/1 phase0 timed story only; native flag5 advances controller48/0.
    boolean cut14=Boolean.getBoolean("dartfield.cut14")&&retail.cut==14
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==1
      &&!legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x5);
    // Audited17/0 phase0 only; native flag46 advances controller57/0.
    boolean cut17=Boolean.getBoolean("dartfield.cut17")&&retail.cut==17
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==0
      &&!legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x46);
    // Audited22/0 phase0 only; native flag9 advances controller72/0.
    boolean cut22=Boolean.getBoolean("dartfield.cut22")&&retail.cut==22
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==0
      &&!legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x9);
    // Controller allocation follows SubmapLoadEvent; phase is guarded at render.
    boolean cut38=retail.cut==38&&(Boolean.getBoolean("dartfield.cut38")
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==0
      ||Boolean.getBoolean("dartfield.cut38Opening")&&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==4);
    boolean cut42=retail.cut==42&&Boolean.getBoolean("dartfield.cut42")&&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==0;
    boolean cut41=retail.cut==41&&Boolean.getBoolean("dartfield.cut41AxHd")&&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==1;
    boolean cut43=retail.cut==43&&cut43Eligible();
    boolean cut40=retail.cut==40&&Boolean.getBoolean("dartfield.cut40")&&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==5;
    boolean cut39=retail.cut==39&&cut39Eligible();
    boolean cut10=Boolean.getBoolean("dartfield.cut10")&&retail.cut==10;
    boolean cut657=Boolean.getBoolean("dartfield.cut657")&&retail.cut==657;
    boolean cut627=Boolean.getBoolean("dartfield.cut627")&&retail.cut==627
      &&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==11;
    boolean cut97=Boolean.getBoolean("dartfield.cut97")&&retail.cut==97
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==127 ||
        Boolean.getBoolean("dartfield.cut97Return")&&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==25);
    boolean cut674=Boolean.getBoolean("dartfield.cut674")&&retail.cut==674;
    boolean cut726=Boolean.getBoolean("dartfield.cut726")&&retail.cut==726;
    boolean model7=cut657&&Boolean.getBoolean("dartfield.cut657Model7");
    boolean rescue704=Boolean.getBoolean("dartfield.rescue704")&&retail.cut==704;
    boolean cut115=Boolean.getBoolean("dartfield.cut115")&&retail.cut==115; // cut 115 Dart is the detailed model c98e332e (DRGN21/350 file 0), bind = dartfield.detailedAssetDir
    boolean detailed=cut115||listDetailed||cut726||rescue704||Boolean.getBoolean("dartfield.detailed")&&retail.cut==5
      ||Boolean.getBoolean("dartfield.forestRoutes")&&(retail.cut==5||retail.cut==625||retail.cut==6)||forest7||cut9||cut10||cut11||cut13||cut14||cut17||cut22||cut38||cut39||cut40||cut43;
      boolean devFieldOnly=activeImportedPackage()!=null&&System.getProperty("dartfield.assetDir")==null&&System.getProperty("dartfield.cut12AssetDir")==null&&System.getProperty("dartfield.lowDetailAssetDir")==null&&System.getProperty("dartfield.detailedAssetDir")==null&&System.getProperty("dartfield.cut227AssetDir")==null&&System.getProperty("dartfield.cut112AssetDir")==null&&System.getProperty("dartfield.cut113AssetDir")==null&&System.getProperty("dartfield.cut460AssetDir")==null&&System.getProperty("dartfield.cut462AssetDir")==null&&System.getProperty("dartfield.cut459AssetDir")==null&&System.getProperty("dartfield.cut457AssetDir")==null&&System.getProperty("dartfield.cut11AssetDir")==null&&System.getProperty("dartfield.cut13AssetDir")==null&&System.getProperty("dartfield.cut14AssetDir")==null&&System.getProperty("dartfield.cut17AssetDir")==null&&System.getProperty("dartfield.cut22AssetDir")==null&&System.getProperty("dartfield.cut38AssetDir")==null&&System.getProperty("dartfield.cut39AssetDir")==null&&System.getProperty("dartfield.cut40AssetDir")==null&&System.getProperty("dartfield.cut42AssetDir")==null&&System.getProperty("dartfield.axAssetDir")==null&&System.getProperty("dartfield.cut43AssetDir")==null;
      if(devFieldOnly){loadGlobal(event,retail);return;}
      if(retail.cut!=725&&retail.cut!=12&&!cut627&&!cut97&&!cut674&&!cut657&&!later&&!bale&&!detailed&&!cut227&&!cut112&&!cut121&&!cut122&&!listNative&&!listCut12&&!listLow&&!cut123&&!cut120&&!cut119&&!cut118&&!cut117&&!cut116&&!cut114&&!cut113&&!cut460&&!cut461&&!cut462&&!cut459&&!cut457&&!cut42&&!cut41)return;
    boolean cut12=retail.cut==12||cut121||listCut12,lowDetail=retail.cut==15||bale||cut674||cut97||cut627||cut118||listLow;
    String assetDir=System.getProperty(cut43?"dartfield.cut43AssetDir":cut41?"dartfield.axAssetDir":cut42?"dartfield.cut42AssetDir":cut40?"dartfield.cut40AssetDir":cut39?"dartfield.cut39AssetDir":cut38?"dartfield.cut38AssetDir":cut22?"dartfield.cut22AssetDir":cut17?"dartfield.cut17AssetDir":cut14?"dartfield.cut14AssetDir":cut13?"dartfield.cut13AssetDir":cut11?"dartfield.cut11AssetDir":cut457?"dartfield.cut457AssetDir":cut459?"dartfield.cut459AssetDir":cut462?"dartfield.cut462AssetDir":cut460?"dartfield.cut460AssetDir":cut113?"dartfield.cut113AssetDir":cut112?"dartfield.cut112AssetDir":cut227?"dartfield.cut227AssetDir":detailed?"dartfield.detailedAssetDir":lowDetail?"dartfield.lowDetailAssetDir":cut12?"dartfield.cut12AssetDir":"dartfield.assetDir");
    if(assetDir==null)return;
    try {
      var assets=Path.of(assetDir);String bodySha=cut41?DartFieldModel.AX_SHA:cut460?DartFieldModel.CUT460_SHA:cut112||cut113?DartFieldModel.CUT112_SHA:cut227?DartFieldModel.CUT227_SHA:detailed?DartFieldModel.DETAILED_SHA:lowDetail?DartFieldModel.LOW_DETAIL_SHA:cut12?DartFieldModel.CUT12_SHA:DartFieldModel.NATIVE_SHA;
      var files=DevelopmentAssetSource.fieldPath(cut43?"SECT/DRGN21.BIN/134":cut41?"SECT/DRGN21.BIN/128":cut42?"SECT/DRGN21.BIN/131":cut40?"SECT/DRGN21.BIN/125":cut39?"SECT/DRGN21.BIN/122":cut38?"SECT/DRGN21.BIN/119":cut22?"SECT/DRGN21.BIN/71":cut17?"SECT/DRGN21.BIN/56":cut14?"SECT/DRGN21.BIN/47":cut13?"SECT/DRGN21.BIN/44":cut11?"SECT/DRGN21.BIN/38":cut457?"SECT/DRGN23.BIN/386":cut459?"SECT/DRGN23.BIN/392":cut462?"SECT/DRGN23.BIN/401":cut461?"SECT/DRGN23.BIN/398":cut460?"SECT/DRGN23.BIN/395":rescue704?"SECT/DRGN21.BIN/719":cut657?"SECT/DRGN21.BIN/680":cut726?"SECT/DRGN21.BIN/728":cut674?"SECT/DRGN21.BIN/692":cut97?"SECT/DRGN21.BIN/296":cut627?"SECT/DRGN21.BIN/620":cut9?"SECT/DRGN21.BIN/32":cut10?"SECT/DRGN21.BIN/35":cut115?"SECT/DRGN21.BIN/350":cut121?"SECT/DRGN21.BIN/368":(listDetailed||listNative||listCut12||listLow)?cutBank(retail.cut):cut122?"SECT/DRGN21.BIN/371":cut123?"SECT/DRGN21.BIN/374":cut120?"SECT/DRGN21.BIN/365":cut119?"SECT/DRGN21.BIN/362":cut118?"SECT/DRGN21.BIN/359":cut117?"SECT/DRGN21.BIN/356":cut116?"SECT/DRGN21.BIN/353":cut114?"SECT/DRGN21.BIN/347":cut113?"SECT/DRGN21.BIN/344":cut112?"SECT/DRGN21.BIN/341":cut227?"SECT/DRGN22.BIN/686":forest7?"SECT/DRGN21.BIN/26":detailed?"SECT/DRGN21.BIN/20":bale?"SECT/DRGN21.BIN/284":lowDetail?"SECT/DRGN21.BIN/50":cut12?"SECT/DRGN21.BIN/41":"SECT/DRGN21.BIN/725");
      String[] names=cut41?new String[]{"33"}:cut42&&Boolean.getBoolean("dartfield.cut42Sword")?new String[]{"0","165"}:model7?new String[]{"0","231"}:rescue704?new String[]{"0","99"}:cut121&&Boolean.getBoolean("dartfield.cut121Sword")?new String[]{"0","198"}:retail.cut==725&&Boolean.getBoolean("dartfield.nativeSword")?new String[]{"0","66"}:swordFile(retail.cut)!=null?new String[]{modelFile(retail.cut),swordFile(retail.cut)}:new String[]{modelFile(retail.cut)};String[] hashes={cut657?DartFieldSword.NATIVE_SHA:bodySha,model7?bodySha:DartFieldSword.NATIVE_SHA};
      var expected=new HashMap<String,Boolean>();
      for(int i=0;i<names.length;i++) {
        var path=files.resolve(names[i]);if(!DartFieldModel.hash(path).equals(hashes[i]))throw new IllegalStateException("Native source changed");
        var canonical=new CContainer("Verified Dart field identity",new FileData(Files.readAllBytes(path)));
        expected.put(fingerprint(canonical.tmdPtr_00.tmd.objTable),cut657?i==0:i==1);
      }
      String model2Fingerprint=null;
      TmdObjTable1c[] axTables=null;
      if(cut42&&Boolean.getBoolean("dartfield.cut42AxHd")&&System.getProperty("dartfield.axAssetDir")!=null){
        var path=files.resolve("33");
        if(!DartFieldModel.AX_SHA.equals(DartFieldModel.hash(path)))throw new IllegalStateException("Ax source changed");
        axTables=new CContainer("Verified ax identity",new FileData(Files.readAllBytes(path))).tmdPtr_00.tmd.objTable;
      }
      if(cut97&&Boolean.getBoolean("dartfield.cut97Model2")) {
        var path=files.resolve("66");
        if(!DartFieldModel.hash(path).equals(DartFieldModel.CUT112_SHA))throw new IllegalStateException("Cut97 model2 source changed");
        var canonical=new CContainer("Verified cut97 model2",new FileData(Files.readAllBytes(path)));
        model2Fingerprint=fingerprint(canonical.tmdPtr_00.tmd.objTable);
      }
      String nativeSecondFp=null;
      if(cut118){var path=files.resolve("165");if(!DartFieldModel.hash(path).equals(DartFieldModel.NATIVE_SHA))throw new IllegalStateException("Cut118 native Dart source changed");nativeSecondFp=fingerprint(new CContainer("Verified cut118 native Dart",new FileData(Files.readAllBytes(path))).tmdPtr_00.tmd.objTable);}      for(var object:event.submapObjects) {
        if(object.model==null)continue;var tables=object.model.tmdPtr_00.tmd.objTable;
        String identity=fingerprint(tables);
        if(inPlan(retail.cut))org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField identity cut {} parts {} match={}",retail.cut,tables.length,expected.containsKey(identity));
        if(identity.equals(nativeSecondFp)){targets.add(new Target(tables,false,Path.of(System.getProperty("dartfield.assetDir")),DartFieldModel.NATIVE_SHA));continue;}        if(axTables!=null&&identity.equals(fingerprint(axTables))){
          targets.add(new Target(tables,false,Path.of(System.getProperty("dartfield.axAssetDir")),DartFieldModel.AX_SHA));continue;
        }
        if(identity.equals(model2Fingerprint)) {
          targets.add(new Target(tables,false,Path.of(System.getProperty("dartfield.cut112AssetDir")),DartFieldModel.CUT112_SHA));
          continue;
        }
        var sword=expected.get(identity);
        if(sword!=null)targets.add((rescue704||cut121)&&sword
          ?new Target(tables,true,Path.of(System.getProperty("dartfield.assetDir")),DartFieldModel.NATIVE_SHA)
          :new Target(tables,sword,assets,bodySha));
        else if(inPlan(retail.cut)) { // Dart's armed forms are separate native models: recognised by geometry in every cut of the plan
          var form=globalForms().get(identity);
          if("sword".equals(form)&&System.getProperty("dartfield.assetDir")!=null)targets.add(new Target(tables,true,Path.of(System.getProperty("dartfield.assetDir")),DartFieldModel.NATIVE_SHA));
          else if("cut112".equals(form)&&System.getProperty("dartfield.cut112AssetDir")!=null)targets.add(new Target(tables,true,Path.of(System.getProperty("dartfield.cut112AssetDir")),DartFieldModel.CUT112_SHA));
        }
      }
      smap=event.getEngineState();
    } catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).error("Dart field identity setup failed; retaining native models",e);}
  }
  /** Built-in V3 Dart for every family form and the cut 703 chase; an imported package still wins on the forms it covers. */
  private void loadGlobalBuiltin(SubmapLoadEvent event, RetailSubmap retail, Path assets) {
    var variants=DartV3Field.matches(DevelopmentAssetSource.fieldRoot());
    var claimed=Collections.newSetFromMap(new IdentityHashMap<TmdObjTable1c[],Boolean>());
    for(var object:event.submapObjects) {
      if(object.model==null)continue;
      var tables=object.model.tmdPtr_00.tmd.objTable;
      if(!claimed.add(tables))continue;
      try {
        var match=variants.get(fingerprint(tables));
        if(match==null||tables.length!=match.form().parts())continue;
        var form=match.form();
        var imported=activeImportedPackage()==null?null:activeImportedPackage().formFor(match.canonicalSha(),tables);
        boolean sword=legend.game.combat.hd.FieldFamilyCatalog.WEAPON_SWORD.equals(form.weapon());
        targets.add(new Target(tables,sword,assets,match.canonicalSha(),imported,form));
        org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField global match cut {} variant={} parts={} sword={} body=v3 importedForm={}",retail.cut,form.id(),tables.length,sword,imported==null?"none":imported.id());
      } catch(Exception e) {
        org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).warn("DartField global candidate unavailable on cut {}; native fallback: {}",retail.cut,e.toString());
      }
    }
    if(!targets.isEmpty())smap=event.getEngineState();
    org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField globalMatch loaded: cut={} objects={} matchedTargets={}",retail.cut,event.submapObjects.size(),targets.size());
  }
  private void loadGlobal(SubmapLoadEvent event, RetailSubmap retail) {
    String builtin=System.getProperty(DartV3Field.PROPERTY);
    if(builtin!=null&&!builtin.isBlank()){loadGlobalBuiltin(event,retail,Path.of(builtin));return;}
    String masterProp=System.getProperty("dartfield.master");
    if(!ReleaseRuntime.enabled()&&(masterProp==null||masterProp.isBlank()))return;
    var master=ReleaseRuntime.enabled()?null:Path.of(masterProp);
    var variants=globalVariants(DevelopmentAssetSource.fieldRoot());
    var claimed=Collections.newSetFromMap(new IdentityHashMap<TmdObjTable1c[],Boolean>());
    for(var object:event.submapObjects) {
      if(object.model==null)continue;
      var tables=object.model.tmdPtr_00.tmd.objTable;
      if(!claimed.add(tables))continue;
      try {
        String id=fingerprint(tables);
        var v=variants.get(id);
        if(v==null||tables.length!=v.partCount())continue;
        final var imported=activeImportedPackage()==null?null:activeImportedPackage().formFor(v.canonicalSha(),tables);
        String dir=System.getProperty(v.assetProp());
        if((dir==null||dir.isBlank())&&imported==null)continue;
        Path assets=null;
        if(dir!=null&&!dir.isBlank()) {
          try {
            assets=Path.of(dir);
            DartFieldModel.verifiedData(assets,master,v.bodySha());
          } catch(Exception e) {
            if(imported==null)throw e;
            // The imported body does not depend on the V2 assets; only the V2 fallback is lost.
            assets=null;
            org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).warn("Dart V2 {} assets unavailable on cut {}; native is the fallback: {}",v.name(),retail.cut,e.toString());
          }
        }
        targets.add(new Target(tables,v.sword(),assets,v.bodySha(),imported,null));
        org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField global match cut {} variant={} parts={} sword={} importedForm={}",retail.cut,v.name(),tables.length,v.sword(),imported==null?"none":imported.id());
      } catch(Exception e) {
        org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).warn("DartField global candidate unavailable on cut {}; native fallback: {}",retail.cut,e.toString());
      }
    }
    if(!targets.isEmpty())smap=event.getEngineState();
    org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField globalMatch loaded: cut={} objects={} matchedTargets={}",retail.cut,event.submapObjects.size(),targets.size());
  }
  /** Bank of a generic-list cut from -Ddartfield.cutBanks=cut:disc:file,... (NEWROOT early file; bank = 3*file+5); default DRGN21 file=cut. */
  private static String cutBank(int cut){
    int disc=1,file=cut;var entry=plan().get(cut);if(entry!=null)return "SECT/DRGN2"+entry[1]+".BIN/"+(3*Integer.parseInt(entry[2])+5);var v=System.getProperty("dartfield.cutBanks");
    if(v!=null)for(var s:v.split(",")){var p=s.trim().split(":");if(p.length==3&&p[0].equals(Integer.toString(cut))){disc=Integer.parseInt(p[1]);file=Integer.parseInt(p[2]);}}
    return "SECT/DRGN2"+disc+".BIN/"+(3*file+5);
  }
  /** Model file inside the cut bank holding Dart (plan field 5, e.g. cut 165 = 66, cut 166 = 33); default 0. */
  private static String modelFile(int cut){var e=plan().get(cut);return e!=null&&e.length>3?e[3]:"0";}
  private static java.util.Map<Integer,String[]> planCache;
  /** -Ddartfield.cutPlanFile=<file>: lines cut:mode:disc:file (mode native|cut12|low|detailed) replace the long -D lists (Windows command-line limit). */
  private static synchronized java.util.Map<Integer,String[]> plan(){
    if(planCache!=null)return planCache;
    planCache=new java.util.HashMap<>();var f=System.getProperty("dartfield.cutPlanFile");
    if(f!=null)try{for(var line:java.nio.file.Files.readAllLines(java.nio.file.Path.of(f))){var p=line.trim().split(":");if(p.length==4)planCache.put(Integer.parseInt(p[0]),new String[]{p[1],p[2],p[3]});else if(p.length==5)planCache.put(Integer.parseInt(p[0]),new String[]{p[1],p[2],p[3],p[4]});}}catch(Exception e){org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).error("Cut plan file unreadable",e);}
    return planCache;
  }
  public static boolean inPlan(int cut){return plan().containsKey(cut);}
  private static boolean inCuts(String property,int cut){
    var entry=plan().get(cut);
    if(entry!=null){String mode=property.endsWith("nativeCuts")?"native":property.endsWith("cut12Cuts")?"cut12":property.endsWith("lowDetailCuts")?"low":property.endsWith("detailedCuts")?"detailed":"";if(!mode.isEmpty())return entry[0].equals(mode);}
    var v=System.getProperty(property);if(v==null)return false;for(var s:v.split(","))if(s.trim().equals(Integer.toString(cut)))return true;return false;}
  @EventListener public void lifecycle(ScriptLifecycleEvent event) {
    party.lifecycle(event);
    int index=event.scriptIndex;
    if(event.getLifecycle()==ScriptLifecycleEvent.Lifecycle.PRE_DEALLOCATE){remove(index);return;}
    var entry=entries.get(index);
    if(event.getLifecycle()==ScriptLifecycleEvent.Lifecycle.POST_RENDER_CALLBACK) {
      if(entry!=null&&entry.replacing) {
        entry.owner.model_00.partInvisible_f4=entry.visibility;entry.replacing=false;
        if(entry.importedMesh!=null) {
          entry.importedMesh.queue(entry.owner.model_00,entry.owner.texture);entry.wasHd=true;
          if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(entry.owner.model_00);
          boolean builtin=DartV3Field.PACKAGE_ID.equals(entry.importedMesh.packageId());
          if(entry.importedMesh.hasSword()){if(builtin)v3SwordFrames++;else importedSwordFrames++;}
          if(legend.game.devbridge.NativeActorDiscovery.enabled()) {
            legend.game.devbridge.NativeActorDiscovery.submitHd(entry.owner.model_00);
          }
          if(builtin){v3Frames++;if(DartFieldModel.AX_SHA.equals(entry.target.bodySha))axFrames++;}else importedFrames++;
          if(entry.importedMesh.lastCorrectionApplied)importedCorrectionsApplied++;
          lastSkinNanos=entry.importedMesh.lastSkinNanos;lastUploadNanos=entry.importedMesh.lastUploadNanos;
        } else {
          entry.mesh.queue(entry.owner.model_00,entry.owner.texture);entry.wasHd=true;
          if(legend.game.npc.UserNpcReplacement.hasActiveRules()) legend.game.npc.UserNpcReplacement.submitHd(entry.owner.model_00);
          if(legend.game.devbridge.NativeActorDiscovery.enabled()) {
            legend.game.devbridge.NativeActorDiscovery.submitHd(entry.owner.model_00);
          }
          if(DartFieldModel.AX_SHA.equals(entry.target.bodySha))axFrames++;
          if(entry.target.sword)swordFrames++;else fullFrames++;
          lastSkinNanos=entry.mesh.lastSkinNanos;lastUploadNanos=entry.mesh.lastUploadNanos;
        }
      }
      return;
    }
    if(event.getLifecycle()!=ScriptLifecycleEvent.Lifecycle.PRE_RENDER_CALLBACK||smap==null)return;
    var state=SCRIPTS.getState(index);
    if(state==null||!(state.innerStruct_00 instanceof SubmapObject210 owner))return;
    if(currentEngineState_8004dd04!=smap){clear();smap=null;return;}
    if(!isGlobalMatch()) {
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==13
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=0
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0
        ||legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x42))){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==14
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=1
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0
        ||legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x5))){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==17
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=0
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0
        ||legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x46))){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==42
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=0
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0)){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==41
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=1
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0)){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==40
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=5
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0)){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==39&&!cut39Eligible()){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==43
      &&(!cut43Eligible()||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0)){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==38
      &&((legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=0
          &&!(Boolean.getBoolean("dartfield.cut38Opening")&&legend.game.Scus94491BpeSegment_8005.submapScene_80052c34==4))
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0)){remove(index);return;}
    if(smap.submap instanceof RetailSubmap retail&&retail.cut==22
      &&(legend.game.Scus94491BpeSegment_8005.submapScene_80052c34!=0
        ||smap.submapControllerState_800c6740==null||smap.submapControllerState_800c6740.getStor(31)!=0
        ||legend.game.Scus94491BpeSegment_800b.gameState_800babc8.scriptFlags2_bc.get(0x9))){remove(index);return;}
    }
    Target target=null;
    for(var candidate:targets)if(sameTables(owner.model_00,candidate.tables)){target=candidate;break;}
    if(entry!=null&&(entry.owner!=owner||entry.target!=target)){remove(index);entry=null;}
    if(target==null){identityRejections++;return;}
    if(!enabled||owner.hidden_128||state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT)){if(smap.submap instanceof RetailSubmap rh&&inPlan(rh.cut)&&maskLogged.add("h"+rh.cut+":"+index))org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField skip cut {} script {} enabled={} hidden={} flags={}",rh.cut,index,enabled,owner.hidden_128,state.hasAnyFlag(FLAG_RENDERER_NOT_SET|FLAG_CHILD_SCRIPT));if(entry!=null&&entry.wasHd){invalidateNativeCoordinates(owner.model_00);entry.wasHd=false;}return;}
    // Preserve scripted part hiding through native fallback until mixed-triangle
    // visibility mapping has its own validation. Keep the normal native shadow.
    if(owner.model_00.partInvisible_f4!=0){if(entry!=null&&entry.wasHd){invalidateNativeCoordinates(owner.model_00);entry.wasHd=false;}visibilityFallbacks++;if(smap.submap instanceof RetailSubmap rv&&inPlan(rv.cut)&&maskLogged.add(rv.cut+":"+Long.toHexString(owner.model_00.partInvisible_f4)))org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField visibility fallback cut {} mask 0x{} parts {}",rv.cut,Long.toHexString(owner.model_00.partInvisible_f4),owner.model_00.modelParts_00.length);return;}
    if(entry==null) {
      final var form=target.importedForm();
      final ImportedFieldPackage imp=form!=null?activeImportedPackage():null;
      if(imp!=null&&!importedFailed.contains(target)) {
        try {
          var imported=imp.createModel(form);
          if(legend.game.combat.hd.FieldFamilyCatalog.WEAPON_SWORD.equals(form.weapon())) {
            try{imported.attachSword(new DartFieldSword(DevelopmentAssetSource.fieldPath("SECT/DRGN21.BIN/725/66")));}
            catch(Exception|Error swordFailure){imported.delete();throw swordFailure;}
            importedSwordCreated++;
          }
          entry=new Entry(owner,target,imported);
          entries.put(index,entry);
          importedCreated++;lastImportedModel=imported;
          lastImportedPackageId=imported.packageId();
          org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField imported package {} active on cut {} script {} form {}",imported.packageId(),smap.submap instanceof RetailSubmap r?r.cut:-1,index,form.id());
        } catch(Exception e) {
          importedFailed.add(target);
          org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).error("Imported Dart field package rejected; falling back to the built-in Dart",e);
        }
      }
      if(entry==null&&target.builtinForm()!=null&&!failed.contains(target)) {
        try {
          var mesh=DartV3Field.createModel(target.assets(),target.builtinForm());
          if(target.sword()) {
            try{mesh.attachSword(new DartFieldSword(DevelopmentAssetSource.fieldPath("SECT/DRGN21.BIN/725/66")));}
            catch(Exception|Error swordFailure){mesh.delete();throw swordFailure;}
            v3SwordCreated++;
          }
          entry=new Entry(owner,target,mesh);entries.put(index,entry);
          v3Created++;lastV3Model=mesh;
          org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField V3 created cut {} script {} form {}",smap.submap instanceof RetailSubmap r?r.cut:-1,index,target.builtinForm().id());
        } catch(Exception e){failed.add(target);org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).error("Dart V3 field body failed; retaining native model",e);}
      }
      if(entry==null&&target.builtinForm()==null&&!failed.contains(target)&&target.assets()!=null) {
        try {
          var master=ReleaseRuntime.enabled()?null:Path.of(System.getProperty("dartfield.master"));
          var mesh=new DartFieldModel(target.assets,master,target.sword,target.bodySha);
          entry=new Entry(owner,target,mesh);entries.put(index,entry);created++;if(legend.game.submap.fieldparty.PoseCorrections.path()!=null)legend.game.submap.fieldparty.PoseEditorLauncher.openOnce();if(smap.submap instanceof RetailSubmap rc&&inPlan(rc.cut))org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).info("DartField HD created cut {} script {}",rc.cut,index);
        } catch(Exception e){failed.add(target);org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).error("Dart field mesh failed; retaining native model",e);}
      }
    }
    if(entry==null)return;
    try {
      if(entry.importedMesh!=null) {
        int cut=smap.submap instanceof RetailSubmap r?r.cut:-1;
        int scene=legend.game.Scus94491BpeSegment_8005.submapScene_80052c34;
        entry.importedMesh.update(owner.model_00,cut,scene,owner.animIndex_132);
      } else {
        entry.mesh.update(owner.model_00,owner.animIndex_132);
      }
      entry.visibility=owner.model_00.partInvisible_f4;
      // The ax stays in the native render path with its original texture,
      // local transform, lighting and depth; only the15 body parts are skipped.
      owner.model_00.partInvisible_f4=DartFieldModel.AX_SHA.equals(target.bodySha)?~(1L<<2):-1L;entry.replacing=true;
    } catch(Exception e) {
      if(entry.importedMesh!=null&&!DartV3Field.PACKAGE_ID.equals(entry.importedMesh.packageId()))importedFailed.add(target);else failed.add(target);
      remove(index);
      org.apache.logging.log4j.LogManager.getLogger(DartFieldMod.class).error("Dart field pose failed; retaining native/production model",e);
    }
  }
  /** Skipped native draws may leave cached child world transforms, especially while paused. */
  public static void invalidateNativeCoordinates(Model124 model){model.coord2_14.flg=0;for(var part:model.modelParts_00)part.coord2_04.flg=0;}
  private void remove(int index) {
    var entry=entries.remove(index);
    if(entry!=null){
      if(entry.replacing)entry.owner.model_00.partInvisible_f4=entry.visibility;
      invalidateNativeCoordinates(entry.owner.model_00);
      if(entry.importedMesh!=null&&DartV3Field.PACKAGE_ID.equals(entry.importedMesh.packageId())){if(lastV3Model==entry.importedMesh)lastV3Model=null;if(entry.importedMesh.hasSword())v3SwordDeleted++;entry.importedMesh.delete();v3Deleted++;}
      else if(entry.importedMesh!=null){if(lastImportedModel==entry.importedMesh)lastImportedModel=null;if(entry.importedMesh.hasSword())importedSwordDeleted++;entry.importedMesh.delete();importedDeleted++;}
      else{entry.mesh.delete();deleted++;}
    }
  }
  private void clear(){for(int index:entries.keySet().toArray(Integer[]::new))remove(index);}
}
