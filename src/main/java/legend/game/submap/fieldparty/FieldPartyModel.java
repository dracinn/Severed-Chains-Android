package legend.game.submap.fieldparty;

import legend.game.release.ReleaseRuntime;

import com.google.gson.JsonParser;
import legend.core.gte.MV;
import legend.core.renderer.*;
import legend.game.combat.trellis.HdRenderContext;
import legend.game.combat.trellis.TrellisMeshData;
import legend.game.types.Keyframe0c;
import legend.game.types.Model124;
import org.joml.Matrix3f;
import org.joml.Vector3f;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import static legend.core.GameEngine.*;
import static legend.core.MathHelper.psxDegToRad;
import static legend.game.Graphics.GsGetLw;

/** Character-specific cut7 prototype; no changes to accepted Dart/other character renderers. */
public final class FieldPartyModel {
  public record Spec(String name,String sourceSha,String nativeSha,int nativeFile,int vertices,int triangles,int bank,int cut,String archive) { }
  public static final Spec SHANA=new Spec("shana","b5e794025dfd6fe98ef5e04849d4c66d516499b7fb6701b1c7d62cb1a498b5a3","e77237eb9df8d8027c38c7dcd04381d589da88561119223edadaf9d9d88ea5b5",66,35715,58946,26,7,"DRGN21.BIN");
  public static final Spec LAVITZ=new Spec("lavitz","0cb486f3878d5bc9d2fb3e82912b5728d2a9ca97f2c70162afe49e38a5710044","d92eecc24777812bba9ebe6d0a8a490e84a443bf532cabb8e19dc45371354ae3",99,34751,58688,26,7,"DRGN21.BIN");
  /** Cut 11 party scene: DRGN21 bank 38 logical model 2 (identified by slot order beside Shana's byte-identical model 1 and by the native fit). */
  public static final Spec HASCHEL=new Spec("haschel","0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6","311b906868d0c2beb7183ddce1f6e1debd165b7e22845f79814a0ef3e9c15cea",66,56827,49380,38,11,"DRGN21.BIN");
  /** Cut 461 (DRGN23 bank 398, ice party conversation): model 6 (17 parts; parts 11/12 are static pauldrons) and model 1, identified by the party slot order, native fit and cut 461 party dialogue. */
  public static final Spec KONGOL=new Spec("kongol","1acf9001115f4c5f6f7121029c29a1771b5e3011e82ceda354a6f75bd5ab9b2f","12f102a7a57999768603a98dbcb69997de1636f0ecbcfa701ce4d3e24d559623",198,63504,54661,398,461,"DRGN23.BIN");
  public static final Spec MIRANDA=new Spec("miranda","048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225","337ef5a0f6bbd9ab011504f844241c160123b1cf562b8b8001fb2b1ee7691db5",33,57714,52560,398,461,"DRGN23.BIN");
  // Other native Miranda LODs (same HD master, own fit): #174 DRGN23/134 model 1 (cut 373), #180 DRGN23/140 model 1 (cuts 371, 375; cut 371 loads it as bank 128 model 7, identical sha).
  public static final Spec MIRANDA174=new Spec("miranda174","048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225","9f54a084e209f41625b3fe373f6a759a659858396c90bcd8db773a510ccaa460",33,57714,52560,134,373,"DRGN23.BIN");
  public static final Spec MIRANDA180_371=new Spec("miranda180","048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225","de6029331b24c3bd37d4de7a567a1f67cf0db51d68b5cb37c34516adabb9c39e",33,57714,52560,140,371,"DRGN23.BIN");
  public static final Spec MIRANDA180_375=new Spec("miranda180","048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225","de6029331b24c3bd37d4de7a567a1f67cf0db51d68b5cb37c34516adabb9c39e",33,57714,52560,140,375,"DRGN23.BIN");
  /** 5a144809 DRGN24/848 m0 (file 0): unarmed adult Miranda (cuts 682, 683). */
  public static final Spec MIRANDA848=new Spec("miranda848","048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225","5a1448091b7aec6194f05b5796b5dc5e097c0f316aac22d5c20d6485a3a3768d",0,57714,52560,848,-1,"DRGN24.BIN");
  /** bc3c7daa DRGN23/230 m4 (file 132): armed Miranda with 3-part bow (cuts 405, 423, 437, 546, 737). */
  public static final Spec MIRANDA423W=new Spec("miranda423w","048b2883e9181a0b5419ef5d76b8374a41747e40f8f6c7a6ecb6e1633b7da225","bc3c7daa2685e881595faa9e0bcdd741094e132229cf443cac37abfab3fee03a",132,57714,52560,230,-1,"DRGN23.BIN");
  // Other native Kongol LODs, identity-gated by native TMD fingerprint in any cut listed by -Dfieldparty.extraCuts (cut -1): #107 DRGN21/428 model 9 (17 parts), #96 DRGN21/341 model 2 (18 parts, native blade not reproduced).
  public static final Spec KONGOL107=new Spec("kongol107","1acf9001115f4c5f6f7121029c29a1771b5e3011e82ceda354a6f75bd5ab9b2f","aae927f44d72ffe40a506584af20b2153a8948bd34e31f9de80ab0d3eab1d5a2",297,63504,54661,428,-1,"DRGN21.BIN");
  public static final Spec KONGOL96=new Spec("kongol96","1acf9001115f4c5f6f7121029c29a1771b5e3011e82ceda354a6f75bd5ab9b2f","1e9989774482e28f37d6ea6d0fdaea733070d736c7f55150e5e9bbc68a485d1b",66,63504,54661,341,-1,"DRGN21.BIN");
  // Meru (DRGN23/398 model 2, 27 native parts; sha is the same on every host). HD source = 'Meru - Animated and Rigged.glb' (user-supplied 2026-11-19: same 46,294-triangle mesh as the accepted Meru.glb with a 66-joint skeleton and authored clips; replaces the earlier Meru_AutoRig.glb); identity-gated in cuts listed by -Dfieldparty.extraCuts.
  public static final Spec MERU=new Spec("meru","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","491286a9afe49f0de73467a567e3b14c480ace34d9dfa4d8eca55facf9eb280a",66,54635,46294,398,-1,"DRGN23.BIN");
  /** Armed Meru (#190, cut 381, DRGN23/158 m9, 28 parts: part 27 = native hammer) and Winged Meru (#197, cuts 402/417/419/443/446/494, DRGN23/221 m4, 29 parts: parts 27,28 = Wingly wings). */
  public static final Spec MERU190=new Spec("meru190","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","be27ad1d1981de358963c4141c6ed79783af9a0c89ba6623c483276f9005f73c",297,54635,46294,158,-1,"DRGN23.BIN");
  public static final Spec MERU197=new Spec("meru197","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","210a463925f9a7d39c8ffaff40ccbe6fd3cad0fb3acc47c4c9eab6fefff15ea2",132,54635,46294,221,-1,"DRGN23.BIN");
  // Rose (DRGN23/398 model 3 = file 99, 17 native parts; same native model as the cut 704 Rose, sha 70a79c1e...). HD source = user-supplied 'Rose - V3 - Walk animation included.glb' (Tripo mesh identical to V2, 65 Mixamo joints, authored clips incl. walk); identity-gated in cuts listed by -Dfieldparty.extraCuts.
  public static final Spec ROSE=new Spec("rose","474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4","70a79c1ec042f7f735f05e375bc10c89251596ebd364ebcaabb8fd4ec4880818",99,55282,48116,398,-1,"DRGN23.BIN");
  // Lavitz LOD of cut 112 (DRGN21/341 model 1 = file 33, 16 native parts: part 3 is the native spear); same HD master as the cut 7 Lavitz, own fit; identity-gated via -Dfieldparty.extraCuts.
  public static final Spec LAVITZ112=new Spec("lavitz112","0cb486f3878d5bc9d2fb3e82912b5728d2a9ca97f2c70162afe49e38a5710044","e983bf43b39de15de116320f66bf5a2f29e2195435c49ae722027b45352c5c0e",33,34751,58688,341,-1,"DRGN21.BIN");
  public static final Spec LAVITZ15W = new Spec("lavitz15w", LAVITZ.sourceSha(), "5c732ab26eb0f4de1bf36d223335d401e00e68bad6bbe2c320ff6ace07f336ac", 363, 34751, 58688, 50, -1, "DRGN21.BIN");
  // Shana LOD of cut 114 (DRGN21/347 model 1 = file 33, 15 native parts, 297 verts); same HD master as the cut 7 Shana, own fit; identity-gated via -Dfieldparty.extraCuts.
  public static final Spec SHANA114=new Spec("shana114","b5e794025dfd6fe98ef5e04849d4c66d516499b7fb6701b1c7d62cb1a498b5a3","5b13118217f5285bdadabfdb0135837ae6cd55e65f2a7bcc2bcdd590347548d5",33,35715,58946,347,-1,"DRGN21.BIN");
  public static final Spec ROSE118=new Spec("rose118","474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4","544cafdad6b9f4f1ad416e4064f2b83b4837c4a90898b83ed51acd1c8fc3588c",99,55282,48116,359,-1,"DRGN21.BIN");
  public static final Spec SHANA121=new Spec("shana121","b5e794025dfd6fe98ef5e04849d4c66d516499b7fb6701b1c7d62cb1a498b5a3","fa74d8d53418e7a7e5fd729236c5195e9885a1917b665662681eddaad4c46dec",33,35715,58946,368,-1,"DRGN21.BIN");
  public static final Spec ROSE121=new Spec("rose121","474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4","d8804e486e8a14fb664a795e485b1e2696b21aaf871bc9fab59d4066738e420c",99,55282,48116,368,-1,"DRGN21.BIN");
  /** Cut 121 cutscene Rose with the drawn weapon (DRGN21/368 model 8 = file 264, 18 parts: part 17 is the native blade, kept native). Same HD Rose, own fit. */
  public static final Spec ROSE121W=new Spec("rose121w","474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4","9aab6827afbdd515f5eec1615401149b28cf9fb583b267d2116f974436ed358a",264,55282,48116,368,-1,"DRGN21.BIN");
  /** Lavitz LOD of cut 656 (Greham scene; DRGN21 file 224 = bank 677 model 1, 15 parts, sha bfc21ed9; also in cuts 15, 31, 109). Same HD Lavitz master, own fit. */
  public static final Spec LAVITZ656=new Spec("lavitz656","0cb486f3878d5bc9d2fb3e82912b5728d2a9ca97f2c70162afe49e38a5710044","bfc21ed9a2c3b00e5a3397c3cd5c6213c698e3347a3b9186233c0bb5f93b4993",33,34751,58688,677,-1,"DRGN21.BIN");
  public static final Spec LLOYD_CLOAKED = new Spec("lloydCloaked",
      "86a85a3b9b72aa89e2d5f37d95448db80c8df0b208a8891bfc7887ad36485a39",
      "702acec4c015da8552fb291735ae7ac518249617ddda9fe95bdf26a3b66a79dd",
      165, 48987, 47254, 284, 93, "DRGN21.BIN");
  /** Haschel LOD hosted by 52 cuts (first: DRGN21/452 model 4 = file 132, sha 20fb0c37, 15 parts, 192 verts; cut 327): same HD master and part order as HASCHEL, native fit error 3e-14. Matched by geometry fingerprint in any cut listed in fieldparty.extraCuts. */
  public static final Spec HASCHEL452=new Spec("haschel452","0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6","20fb0c374a9714e53edeb6a90e3c54f6de3ca22e9fce061cb32b77915f242341",132,56827,49380,452,-1,"DRGN21.BIN");
  /** More Haschel LODs (same HD master and part order as HASCHEL, fit error 3e-14): 329e7b5d DRGN21/95 m4 (34 cuts; geometry twin dec00844 in cut 688 matches by fingerprint), 46f57413 DRGN22/923 m5 (cuts 306, 307), e9769998 DRGN22/809 m5 (cut 268). */
  public static final Spec HASCHEL95=new Spec("haschel95","0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6","329e7b5dc45c842d036a26d906bdea5958c602d17aa2fe32fbc8b081f3e299e4",132,56827,49380,95,-1,"DRGN21.BIN");
  public static final Spec HASCHEL923=new Spec("haschel923","0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6","46f57413b9d743d0464db7e6442057bc4478acf77783de7a7a5288affe6141d1",165,56827,49380,923,-1,"DRGN22.BIN");
  public static final Spec HASCHEL809=new Spec("haschel809","0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6","e97699982dc7f9742307d42eaede0e9cd60b335648321ab32810ef12ccb47e18",165,56827,49380,809,-1,"DRGN22.BIN");
  /** More Meru LODs (same HD master and 27-part order as MERU, fit error 3e-14): 7a1d3742 DRGN22/641 m6 (75 cuts; twin f27c642d in cut 531 matches by fingerprint), a7cbe0de DRGN22/968 m2 (45 cuts), 66fdb24b DRGN22/809 m2 (cuts 268, 306, 307), cbedf9d4 DRGN22/686 m3 (cuts 227, 702). A scripted hide mask on the native model is ignored through -Dfieldparty.ignoreMask. */
  public static final Spec MERU641=new Spec("meru641","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","7a1d37420758db59c8b3cf127e1cfcaa445d7dea0a9fc570f03466a2ce1354d9",198,54635,46294,641,-1,"DRGN22.BIN");
  public static final Spec MERU968=new Spec("meru968","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","a7cbe0def5c18cfd1eea9430b745b5cb1c75a787697415be661dfedf8c6aa022",66,54635,46294,968,-1,"DRGN22.BIN");
  public static final Spec MERU809=new Spec("meru809","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","66fdb24b136b2e3768f7157b457b5d74016ff7420bcff6608557c73891a97c67",66,54635,46294,809,-1,"DRGN22.BIN");
  public static final Spec MERU686=new Spec("meru686","525333fa92fbaa882c59b5f74e88efb731b437c344eed41bfeedc082cd7c355b","cbedf9d418141193d7e6cba72a7c6ab66836fb3692fc47684c7ac4df165a5fbc",99,54635,46294,686,-1,"DRGN22.BIN");
  /** Shana with her bow drawn (cut 30 and 5 more cuts; DRGN21/95 model 8 = file 264, sha 15af2f90, 17 parts): parts 2 and 3 are the bow limbs (native until an HD bow prop exists), the other 15 follow the SHANA114 order. */
  public static final Spec SHANA30W=new Spec("shana30w","b5e794025dfd6fe98ef5e04849d4c66d516499b7fb6701b1c7d62cb1a498b5a3","15af2f9027cd99a6c4b51a5edd83b2607d6a81d335384ad7dc91ffcd480bae22",264,35715,58946,95,-1,"DRGN21.BIN");
  /** Albert as a kneeling prisoner (native "Albert Hostage" 1eb27e61, 18 parts: DRGN21/110 model 1 = cut 35, DRGN21/113 model 5 = cut 36). The HD master is the user's prisoner model RE-POSED to the native kneeling pose (tools/fieldintake/repose_prisoner.py, the original GLB is kept untouched); native parts 13-15 (cuffs/chains) are modelled into the HD mesh. */
  public static final Spec ALBERTPRISON=new Spec("albertprison","c1b862014893fcffe69111464072da2c24746f4b904144357315feddf2f5413a","1eb27e61b7d5026dd01d762e157c996bdcb5483c081afa76be3464ea8d5f5eb5",33,34063,58660,110,-1,"DRGN21.BIN");
  /** Prisoner Albert, user model 3 (Tripo auto-rig, modelled kneeling in the native pose, sha 1a9cb0dc): same native model as ALBERTPRISON, trial alternative selected by the launchers (-Prisoner 3). */
  public static final Spec ALBERTPRISON3=new Spec("albertprison3","1a9cb0dca45cac08d76a6f5480e3b38fbf3ec4fb5875f825d6087f997d8eeafc","1eb27e61b7d5026dd01d762e157c996bdcb5483c081afa76be3464ea8d5f5eb5",33,53080,52641,110,-1,"DRGN21.BIN");
  /** Armed Rose, second native LOD (1b34aba1: DRGN21/98 model 12, 18 parts, 12 cuts): the same part layout, pivots and sizes as ROSE121W with fewer vertices per part, so the same HD binding and the rapier on part 17 (own rapier payload: the prop manifest is keyed to the native sha). */
  public static final Spec ROSE121W2=new Spec("rose121w2","474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4","1b34aba1b490fb2e2a1fa76cacaf0db0bb40e394fe7620ef0541234401d7ec1a",396,55282,48116,98,-1,"DRGN21.BIN");
  /** Native-driven Albert (field LODs, armed = spear at native part 3, drivers shifted like LAVITZ112): f2b558ff DRGN21/689 m10, 4054a9d6 DRGN22/869 m11, unarmed siblings e3f8c3eb DRGN21/329 m5 and 5a1378c5 DRGN22/1136 m5. Same HD master as the authored AlbertFieldMod path (which keeps cuts 11/93/212 and the prisoner). */
  public static final Spec ALBERT689=new Spec("albert689","59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e","f2b558ffbbe2e355b19b3aebe6405257ace5a84950d1ef97b809ba0b979fceda",330,58598,52103,689,-1,"DRGN21.BIN");
  public static final Spec ALBERT869=new Spec("albert869","59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e","4054a9d656246297a0c18b18bec73f467828b4c19d908fd1ba64b438e0740a7e",363,58598,52103,869,-1,"DRGN22.BIN");
  public static final Spec ALBERT329=new Spec("albert329","59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e","e3f8c3eb0fe485b94bff2e7c06f628a1202fbcd51aa34610a631d4bd8014a3c5",165,58598,52103,329,-1,"DRGN21.BIN");
  public static final Spec ALBERT1136=new Spec("albert1136","59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e","5a1378c5864ac2ab3d730af4f480d0a428452effaf855285e293a8cedadb03c5",165,58598,52103,1136,-1,"DRGN22.BIN");
  /** 7d46f6ab DRGN21/536 m3 (file 99): the low-resolution unarmed Albert that cut 423 draws next to the armed one. */
  public static final Spec ALBERT536=new Spec("albert536","59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e","7d46f6abd4cf909b2f68af303929c176606309283ecba9245b5c209af232357e",99,58598,52103,536,-1,"DRGN21.BIN");
  /** 8be1a684 DRGN21/38 m4 (file 132): the cut 11 Albert model. Never applied in the protected authored cuts (11, 93, 212, 232, 327). */
  public static final Spec ALBERT38=new Spec("albert38","59422ba24704459ad0b6e84311a076320d276440e95b25fa6afde545b19c3b8e","8be1a684cddf27126917b7dddbd5c31e0beef2c4b00a5db8d98559d4b3009762",132,58598,52103,38,-1,"DRGN21.BIN");
  /** True for every native LOD that shares the Haschel HD master (folded-arms idle and walk apply to all of them). */
  public static boolean isHaschel(Spec s){return SRC_HASCHEL.equals(s.sourceSha());}
  private static final String SRC_HASCHEL="0709a3c1a575a03ba5112263ddb46e755c82448ebaa26d27270948204467eec6";
  /** True for every native LOD that shares the Kongol HD master. */
  public static boolean isKongol(Spec s){return SRC_KONGOL.equals(s.sourceSha());}
  private static final String SRC_KONGOL="1acf9001115f4c5f6f7121029c29a1771b5e3011e82ceda354a6f75bd5ab9b2f";
  public static final Spec ROSE268=new Spec("rose268","474cf1de1708199191a0a41837ac900c8377146a094fc2b21c1d180f3288c4d4","fd2a390b2d653ea90ff7f4510de51e4425a63c26430c2b87de8a23e20cfa9efd",99,55282,48116,809,-1,"DRGN22.BIN");
  public static final Spec[] ALL={SHANA,LAVITZ,HASCHEL,KONGOL,MIRANDA,MIRANDA174,MIRANDA180_371,MIRANDA180_375,MIRANDA848,MIRANDA423W,KONGOL107,KONGOL96,MERU,MERU190,MERU197,ROSE,LAVITZ112,SHANA114,ROSE118,SHANA121,ROSE121,ROSE121W,LAVITZ656,LLOYD_CLOAKED,HASCHEL452,HASCHEL95,HASCHEL923,HASCHEL809,SHANA30W,MERU641,MERU968,MERU809,MERU686,ALBERTPRISON,ALBERTPRISON3,ROSE121W2,ALBERT689,ALBERT869,ALBERT329,ALBERT1136,ALBERT536,ALBERT38,ROSE268,LAVITZ15W};
  public static String hash(Path p)throws Exception{return legend.game.submap.dartfield.DartFieldModel.hash(p);}
  public static TrellisMeshData verifiedData(Path assets,Path source,Spec spec)throws Exception {
    var m=JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    boolean sourceMatches=ReleaseRuntime.enabled()?ReleaseRuntime.matchesLineage(assets,spec.sourceSha):spec.sourceSha.equals(hash(source));
    if(!sourceMatches||!spec.sourceSha.equals(m.get("source_sha256").getAsString())||!spec.nativeSha.equals(m.get("native_sha256").getAsString())||!spec.name.equals(m.get("character").getAsString())||m.get("version").getAsInt()!=1||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(m.get("baseline_commit").getAsString()))throw new IllegalArgumentException("Party source/identity/baseline mismatch");
    var expected=Set.of("bind.json","mesh.trls","native-weights.bin","basecolor.png");var files=m.getAsJsonObject("files");
    if(!files.keySet().equals(expected))throw new IllegalArgumentException("Party manifest file contract");
    for(var name:expected)if(!hash(assets.resolve(name)).equals(files.get(name).getAsString()))throw new IllegalArgumentException("Party asset hash mismatch: "+name);
    var bind=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject();
    if(!spec.nativeSha.equals(bind.get("native_sha256").getAsString()))throw new IllegalArgumentException("Party bind/native mismatch");
    var data=TrellisMeshData.read(assets.resolve("mesh.trls"));
    if(data.vertices().length!=spec.vertices*16||data.indices().length!=spec.triangles*3)throw new IllegalArgumentException("Party density mismatch");
    return data;
  }
  private final Mesh mesh;private final MeshObj object;private final Texture texture;private final FieldPartySkin skin;private final FieldPartyRigSkin rig;private final MV root=new MV();
  public FieldPartyModel(Path assets,Path source,Spec spec)throws Exception {
    var data=verifiedData(assets,source,spec);int version=JsonParser.parseString(Files.readString(assets.resolve("bind.json"))).getAsJsonObject().get("version").getAsInt();
    if(version!=2&&version!=3)throw new IllegalArgumentException("Unsupported party pose version");
    skin=version==2?new FieldPartySkin(data.vertices(),assets,spec.sourceSha):null;rig=version==3?new FieldPartyRigSkin(data.vertices(),assets,spec.sourceSha):null;
    Texture loaded=null;Mesh made=null;
    try {
      loaded=Texture.filteredPng("Field party "+spec.name+" base color",assets.resolve("basecolor.png"));
      if(standardRender){made=RENDERER.api().makeMesh("Field party "+spec.name,VertexOrder.TRIANGLES,legend.game.combat.trellis.HdLighting.vertices(data),data.indices(),true,false,null,BufferUsage.DYNAMIC);}
      else{int[] adjacency=new int[data.indices().length*2];for(int i=0;i<data.indices().length;i++)adjacency[i*2]=adjacency[i*2+1]=data.indices()[i];
      made=RENDERER.api().makeMesh("Field party "+spec.name,VertexOrder.TRIANGLES_ADJACENCY,legend.game.combat.trellis.HdLighting.vertices(data),adjacency,true,false,null,BufferUsage.DYNAMIC);}
      int offset=0;int[] sizes={4,3,2,1,1,4,1};for(int i=0;i<sizes.length;i++){made.attribute(i,offset,sizes[i],16);offset+=sizes[i];}
      object=new MeshObj("Field party "+spec.name,new Mesh[]{made},false);mesh=made;texture=loaded;
    }catch(Throwable e){if(made!=null)made.delete();if(loaded!=null)loaded.delete();throw e;}
  }
  private final java.util.Map<String,float[]> turns=new java.util.HashMap<>();
  private int turnSamples;public int turnFrame=-1;
  /** Loads hash-checked step-turn palettes (tools/fieldintake/turn_clips/prepare_turn_runtime.py); requires the RigV3 pose path. */
  public void loadTurns(Path dir,Path assets,Spec spec)throws Exception {
    if(rig==null)throw new IllegalArgumentException("Turn clips need the RigV3 pose");
    var m=JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    if(m.get("version").getAsInt()!=1||!spec.name.equals(m.get("character").getAsString())||!spec.sourceSha.equals(m.get("source_sha256").getAsString())||!hash(assets.resolve("bind.json")).equals(m.get("bind_sha256").getAsString())||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(m.get("baseline_commit").getAsString())||m.get("joints").getAsInt()!=rig.joints())throw new IllegalArgumentException("Turn payload identity mismatch");
    var files=m.getAsJsonObject("files");if(files.size()!=10)throw new IllegalArgumentException("Turn payload file contract");
    int samples=m.get("samples").getAsInt();var loaded=new java.util.HashMap<String,float[]>();
    for(var side:new String[]{"L","R"})for(int angle:new int[]{30,60,90,135,180}){
      String name="turn"+side+angle+".bin";if(!files.has(name))throw new IllegalArgumentException("Missing turn clip "+name);
      var file=dir.resolve(name);if(!hash(file).equals(files.get(name).getAsString()))throw new IllegalArgumentException("Turn payload hash mismatch: "+name);
      var b=java.nio.ByteBuffer.wrap(Files.readAllBytes(file)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
      if(b.getInt()!=60||b.getInt()!=rig.joints()||b.getInt()!=samples||b.remaining()!=(long)samples*rig.joints()*21*4)throw new IllegalArgumentException("Turn clip header/length: "+name);
      var p=new float[samples*rig.joints()*21];b.asFloatBuffer().get(p);for(float v:p)if(!Float.isFinite(v))throw new IllegalArgumentException("Nonfinite turn palette: "+name);
      loaded.put("turn"+side+angle,p);
    }
    turns.putAll(loaded);turnSamples=samples;
  }
  private float[] idle,idleBlend;private int idleSamples,idleFps;
  /** Loads the hash-checked clasped-hands idle palettes (tools/fieldintake/haschel_clasped/prepare_clasped_runtime.py); requires the RigV3 pose path. */
  public void loadClasped(Path dir,Path assets,Spec spec)throws Exception {
    if(rig==null)throw new IllegalArgumentException("Clasped idle needs the RigV3 pose");
    var m=JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    if(m.get("version").getAsInt()!=1||!("clasped-idle".equals(m.get("kind").getAsString())||"authored-idle".equals(m.get("kind").getAsString()))||!spec.name.equals(m.get("character").getAsString())||!spec.sourceSha.equals(m.get("source_sha256").getAsString())||!hash(assets.resolve("bind.json")).equals(m.get("bind_sha256").getAsString())||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(m.get("baseline_commit").getAsString())||m.get("joints").getAsInt()!=rig.joints())throw new IllegalArgumentException("Clasped idle identity mismatch");
    var files=m.getAsJsonObject("files");if(files.size()!=1||!files.has("idle.bin"))throw new IllegalArgumentException("Clasped idle file contract");
    if(spec==LLOYD_CLOAKED){
      requireLloydDerivative(m,assets);
      if(m.get("samples").getAsInt()!=40)throw new IllegalArgumentException("Lloyd guard needs the 40-key native cue");
    }
    var file=dir.resolve("idle.bin");if(!hash(file).equals(files.get("idle.bin").getAsString()))throw new IllegalArgumentException("Clasped idle hash mismatch");
    var b=java.nio.ByteBuffer.wrap(Files.readAllBytes(file)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    int fps=b.getInt(),joints=b.getInt(),samples=b.getInt();
    if(fps!=m.get("fps").getAsInt()||fps<=0||joints!=rig.joints()||samples!=m.get("samples").getAsInt()||samples<2||b.remaining()!=(long)samples*joints*21*4)throw new IllegalArgumentException("Clasped idle header/length");
    var p=new float[samples*joints*21];b.asFloatBuffer().get(p);for(float v:p)if(!Float.isFinite(v))throw new IllegalArgumentException("Nonfinite clasped idle palette");
    if(m.has("cut11_owner_joints"))loadCut11OwnerPosture(m.getAsJsonArray("cut11_owner_joints"),spec,p,samples);
    idleBlend=new float[joints*21];idleFps=fps;idleSamples=samples;idle=p;
  }
  public boolean hasClasped(){return idle!=null;}
  private boolean cut11OwnerPosture;
  private boolean applyingCut11OwnerPosture;

  private void loadCut11OwnerPosture(com.google.gson.JsonArray authoredJoints,Spec spec,float[] palette,int samples) {
    final var names=new java.util.HashSet<String>();
    authoredJoints.forEach(name->names.add(name.getAsString()));
    if(spec!=HASCHEL||samples!=2||authoredJoints.size()!=6||
      !names.equals(Set.of("LeftArm","LeftForeArm","LeftHand","RightArm","RightForeArm","RightHand"))||
      !java.util.Arrays.equals(palette,0,palette.length/2,palette,palette.length/2,palette.length)) {
      throw new IllegalArgumentException("Expected Haschel's six-joint static Cut 11 posture");
    }
    final int[] joints=java.util.Arrays.stream(rig.jointOrder()).filter(j->names.contains(rig.jointName(j))).toArray();
    if(joints.length!=names.size())throw new IllegalArgumentException("Cut 11 owner joints missing from rig");
    final Matrix3f[] localRotations=new Matrix3f[joints.length];
    for(int i=0;i<joints.length;i++){
      final int joint=joints[i];
      localRotations[i]=idleRotation(palette,rig.parentOf(joint)).transpose().mul(idleRotation(palette,joint));
    }
    final var delta=new Matrix3f();
    final var inverse=new Matrix3f();
    setBaseFinalCorrector((skin,mappings,model)->{
      if(!applyingCut11OwnerPosture)return;
      // Apply the evaluated local rotations in hierarchy order, preserving every unedited local channel.
      for(int i=0;i<joints.length;i++){
        final int joint=joints[i];
        delta.set(mappings[skin.parentOf(joint)]).mul(localRotations[i]).mul(inverse.set(mappings[joint]).transpose());
        skin.rotateSubtree(mappings,joint,delta);
      }
    });
    cut11OwnerPosture=true;
  }

  private Matrix3f idleRotation(float[] palette,int joint) {
    final var rotation=new Matrix3f();
    final int offset=joint*21;
    for(int row=0;row<3;row++)for(int col=0;col<3;col++)rotation.set(col,row,palette[offset+row*4+col]/rig.scale());
    return rotation;
  }

  boolean hasCut11OwnerPosture(){return cut11OwnerPosture;}

  void updateCut11OwnerPosture(Model124 model){
    applyingCut11OwnerPosture=true;
    try{update(model);}finally{applyingCut11OwnerPosture=false;}
  }
  private final java.util.Map<String,float[]> loco=new java.util.HashMap<>();private final java.util.Map<String,Integer> locoSamples=new java.util.HashMap<>();private final java.util.Map<String,Float> locoStride=new java.util.HashMap<>();private float[] locoBlend;
  /** Loads the hash-checked looping walk/run palettes (tools/fieldintake/prepare_authored_loco.py); requires the RigV3 pose path. */
  public void loadLoco(Path dir,Path assets,Spec spec)throws Exception {
    if(rig==null)throw new IllegalArgumentException("Locomotion clips need the RigV3 pose");
    var m=JsonParser.parseString(Files.readString(dir.resolve("manifest.json"))).getAsJsonObject();
    if(m.get("version").getAsInt()!=1||!"authored-loco".equals(m.get("kind").getAsString())||!spec.name.equals(m.get("character").getAsString())||!spec.sourceSha.equals(m.get("source_sha256").getAsString())||!hash(assets.resolve("bind.json")).equals(m.get("bind_sha256").getAsString())||!"affcef0cba71819515fdf05521c1fedb1d7a92f0".equals(m.get("baseline_commit").getAsString())||m.get("joints").getAsInt()!=rig.joints())throw new IllegalArgumentException("Locomotion payload identity mismatch");
    var files=m.getAsJsonObject("files");
    var clips=m.getAsJsonObject("clips");
    boolean lloyd = spec == LLOYD_CLOAKED;
    var expectedFiles = lloyd ? Set.of("walk.bin") : Set.of("walk.bin","run.bin");
    var expectedClips = lloyd ? Set.of("walk") : Set.of("walk","run");
    if(!files.keySet().equals(expectedFiles)||!clips.keySet().equals(expectedClips))throw new IllegalArgumentException("Locomotion payload file contract");
    if(lloyd)requireLloydDerivative(m,assets);
    var p=new java.util.HashMap<String,float[]>();var n=new java.util.HashMap<String,Integer>();var st=new java.util.HashMap<String,Float>();
    for(var key:expectedClips){
      var file=dir.resolve(key+".bin");if(!hash(file).equals(files.get(key+".bin").getAsString()))throw new IllegalArgumentException("Locomotion payload hash mismatch: "+key);
      var b=java.nio.ByteBuffer.wrap(Files.readAllBytes(file)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
      int fps=b.getInt(),joints=b.getInt(),samples=b.getInt();var meta=clips.getAsJsonObject(key);float stride=meta.get("stride_native").getAsFloat();
      if(fps!=m.get("fps").getAsInt()||joints!=rig.joints()||samples!=meta.get("samples").getAsInt()||samples<2||b.remaining()!=(long)samples*joints*21*4||!Float.isFinite(stride)||stride<=1f)throw new IllegalArgumentException("Locomotion clip header/length: "+key);
      var f=new float[samples*joints*21];b.asFloatBuffer().get(f);for(float v:f)if(!Float.isFinite(v))throw new IllegalArgumentException("Nonfinite locomotion palette: "+key);
      p.put(key,f);n.put(key,samples);st.put(key,stride);
    }
    loco.putAll(p);locoSamples.putAll(n);locoStride.putAll(st);locoBlend=new float[rig.joints()*21];
  }
  private static void requireLloydDerivative(com.google.gson.JsonObject clipManifest,Path assets)throws java.io.IOException {
    var rigManifest=JsonParser.parseString(Files.readString(assets.resolve("manifest.json"))).getAsJsonObject();
    if(!clipManifest.has("derivative_sha256")||!clipManifest.get("derivative_sha256").equals(rigManifest.get("derivative_sha256"))){
      throw new IllegalArgumentException("Lloyd cloth rig and motion derivative differ");
    }
  }
  public boolean hasLoco(String name){return loco.containsKey(name);}
  /** Native units the actor travels per full cycle of the clip without the stance feet sliding. */
  public float locoStride(String name){return locoStride.get(name);}
  /** Poses the mesh in the looping walk/run clip at the given cycle count (fraction = position in the clip; linear blend of the two nearest samples). */
  public void updateLoco(String name,double cycles){
    var p=loco.get(name);int samples=locoSamples.get(name);double pos=(cycles-Math.floor(cycles))*samples;int i0=Math.min((int)pos,samples-1),i1=(i0+1)%samples;float f=(float)(pos-i0);int n=rig.joints()*21;
    for(int k=0;k<n;k++){float a=p[i0*n+k],c=p[i1*n+k];locoBlend[k]=a+(c-a)*f;}
    applyPal(name.equals("walk")?2:3,locoBlend,0);
  }

  /** Poses the mesh in the looping clasped-hands idle at the given time (linear blend of the two nearest 24 fps samples). */
  public void updateIdle(double seconds){
    updateIdleSample(((seconds*idleFps)%idleSamples+idleSamples)%idleSamples);
  }
  /** Pose an authored guard gesture at the corresponding native animation key. */
  public void updateGuard(Model124 model,int framesPerKeyframe){
    int ticks=Math.max(1,Math.round(framesPerKeyframe*model.interpolationScale));
    double key=model.currentKeyframe_94-1.0+model.subFrameIndex/(double)ticks;
    updateIdleSample(Math.max(0,Math.min(idleSamples-1,key)));
  }
  private void updateIdleSample(double pos){
    int i0=(int)pos,i1=(i0+1)%idleSamples;float f=(float)(pos-i0);int n=rig.joints()*21;
    for(int k=0;k<n;k++){float a=idle[i0*n+k],c=idle[i1*n+k];idleBlend[k]=a+(c-a)*f;}
    applyPal(1,idleBlend,0);
  }
  public boolean hasTurn(String name){return turns.containsKey(name);}
  /** Poses the mesh at progress (0..1) of a turn clip so the legs follow the native rotation. */
  public void updateTurn(String name,float progress){
    var p=turns.get(name);int frame=Math.max(0,Math.min(turnSamples-1,Math.round(progress*(turnSamples-1))));
    applyPal(4,p,frame*rig.joints()*21);turnFrame=frame;
  }
  /** Frames over which a change of palette source (idle, walk, run, turn) cross-fades from the last drawn pose; 0 = hard switch (A/B measurement). */
  static final int BLEND=Integer.getInteger("fieldparty.blendFrames",6);
  /** Diagnostics: largest palette entry change at each source switch, and the mean change between consecutive frames of one source. */
  public static final java.util.concurrent.ConcurrentLinkedQueue<String> SWITCHES=new java.util.concurrent.ConcurrentLinkedQueue<>();
  public static volatile double stepSum;public static volatile long stepCount;
  public static volatile double maxAppliedStep;
  private float[] lastPal,mixPal,fromPal;private int palSource=-1,blendLeft;
  private void applyPal(int src,float[] p,int off){
    activeAnimCorrection=null;
    int n=rig.joints()*21;if(mixPal==null){mixPal=new float[n];lastPal=new float[n];fromPal=new float[n];}
    boolean had=palSource>=0;float step=0;if(had)for(int k=0;k<n;k++)step=Math.max(step,Math.abs(p[off+k]-lastPal[k]));
    if(src!=palSource){if(palSource>=0){SWITCHES.add(palSource+"->"+src+" step="+step);blendLeft=BLEND;System.arraycopy(lastPal,0,fromPal,0,n);}palSource=src;}else if(blendLeft==0){stepSum+=step;stepCount++;}
    float[] out=p;int o=off;
    if(blendLeft>0){float w=(float)(BLEND-blendLeft+1)/(BLEND+1);for(int k=0;k<n;k++)mixPal[k]=fromPal[k]+(p[off+k]-fromPal[k])*w;blendLeft--;out=mixPal;o=0;}
    if(had){float applied=0;for(int k=0;k<n;k++)applied=Math.max(applied,Math.abs(out[o+k]-lastPal[k]));if(applied>maxAppliedStep&&applied<1e6&&stepCount>0)maxAppliedStep=applied;}
    System.arraycopy(out,o,lastPal,0,n);rig.applyPalette(out,o,mesh.vertices());poseReady=true;mesh.update();
  }
  private boolean poseReady;
  public void setPose(String joint,float[] axis,float degrees){if(rig==null)throw new IllegalArgumentException("Pose needs the rig pose");rig.setPose(joint,axis,degrees);}
  public void setPoseActive(boolean active){if(rig!=null)rig.setPoseActive(active);}
  public void setReach(FieldPartyRigSkin.Reach r){if(rig==null)throw new IllegalArgumentException("Reach needs the rig pose");rig.setReach(r);}
  /** Replaces Kongol's native folded-arms pose with an authored {@code hd-pose-studio} v1 pose file. */
  private PoseStudioFieldPose studioPose;
  private boolean studioIdle;
  private boolean drawStudioIdle;

  static boolean isUnarmedAlbert(Spec spec) {
    return spec==ALBERT38 || spec==ALBERT329 || spec==ALBERT1136 || spec==ALBERT536;
  }

  boolean hasStudioIdle() { return studioIdle; }

  void updateStudioIdle(Model124 model) {
    drawStudioIdle=true;
    try {
      update(model);
    } finally {
      drawStudioIdle=false;
    }
  }
  private final float[] studioPoseBlend=new float[1];
  private final PoseStudioFieldPose[] activeStudioPose=new PoseStudioFieldPose[1];
  private final java.util.List<FieldAnimationCorrection> animCorrections=new java.util.ArrayList<>();
  private FieldAnimationCorrection activeAnimCorrection;
  private FieldPartyRigSkin.Corrector baseCorrector,baseFinalCorrector;
  private boolean animCorrectorInstalled;
  private int activeCut=-1,activeScene=-1,activeActor=-1,activeSlot=-1;

  public void addAnimationCorrection(Path animCorrFile,Spec spec)throws Exception {
    if(rig==null)throw new IllegalArgumentException("Animation correction needs the RigV3 pose");
    final var corr=FieldAnimationCorrection.load(animCorrFile,rig,spec.sourceSha());
    if(!corr.matchesModelIdentity(spec))throw new IllegalArgumentException("Animation correction identity mismatch for "+spec.name()+": "+animCorrFile);
    animCorrections.add(corr);
    ensureAnimCorrectorInstalled();
  }
  void setBaseCorrector(FieldPartyRigSkin.Corrector c){baseCorrector=c;if(!animCorrectorInstalled)rig.setCorrector(c);}
  void setBaseFinalCorrector(FieldPartyRigSkin.Corrector c){baseFinalCorrector=c;if(!animCorrectorInstalled)rig.setFinalCorrector(c);}
  private void ensureAnimCorrectorInstalled(){
    if(animCorrectorInstalled||rig==null)return;
    animCorrectorInstalled=true;
    rig.setCorrector((skin,mappings,model)->{
      activeAnimCorrection=null;
      for(final var corr:animCorrections){
        if(!applyingCut11OwnerPosture&&corr.matchesActivation(activeCut,activeScene,activeActor,activeSlot,model)
          &&corr.evaluate(FieldAnimationCorrection.keyPosForModel(model),skin,mappings)){
          activeAnimCorrection=corr;
          studioPoseBlend[0]=0f;
          return;
        }
      }
      skin.clearStudioRootShift();
      if(baseCorrector!=null)baseCorrector.correct(skin,mappings,model);
    });
    rig.setFinalCorrector((skin,mappings,model)->{
      if(activeAnimCorrection!=null)return;
      if(baseFinalCorrector!=null)baseFinalCorrector.correct(skin,mappings,model);
    });
  }
  public void setAnimationContext(int cut,int scene,int actor,int slot){activeCut=cut;activeScene=scene;activeActor=actor;activeSlot=slot;}
  public FieldAnimationCorrection activeAnimCorrection(){return activeAnimCorrection;}

  public void loadFoldedPose(Path poseFile,Spec spec)throws Exception {
    if(rig==null)throw new IllegalArgumentException("Folded pose needs the RigV3 pose");
    studioPose=PoseStudioFieldPose.load(poseFile,rig,spec.sourceSha());
    activeStudioPose[0]=studioPose;
    if(isUnarmedAlbert(spec)) {
      final var idleCorrector=studioPose.fullPoseCorrector(rig);
      setBaseCorrector((skin, mappings, model) -> {
        if(drawStudioIdle) idleCorrector.correct(skin, mappings, model);
      });
      studioIdle=true;
      return;
    }
    if(spec.name().equals("kongol96")) {
      studioPose.enableHandRelativeWeapon(rig,"RightHand");
      setBaseCorrector(studioPose.kongol96AxeCorrector(rig,null,null,activeStudioPose,studioPoseBlend));
      return;
    }
    setBaseCorrector(spec.name().startsWith("meru")?studioPose.meruHammerCorrector(rig,studioPoseBlend):spec.name().equals("miranda423w")?studioPose.mirandaBowCorrector(rig,studioPoseBlend):spec.name().startsWith("albert")?studioPose.albertSpearCorrector(rig,studioPoseBlend):studioPose.foldedArmsCorrector(rig));
  }
  void loadKongol96ExtraPoses(Path slot3File,Path slot8File,Spec spec)throws Exception {
    if(rig==null||studioPose==null)throw new IllegalArgumentException("Kongol96 extra poses need base studioPose");
    PoseStudioFieldPose slot3=null;
    if(slot3File!=null){slot3=PoseStudioFieldPose.load(slot3File,rig,spec.sourceSha());slot3.enableHandRelativeWeapon(rig,"RightHand");}
    PoseStudioFieldPose slot8=null;
    if(slot8File!=null){slot8=PoseStudioFieldPose.load(slot8File,rig,spec.sourceSha());slot8.enableHandRelativeWeapon(rig,"RightHand");}
    setBaseCorrector(studioPose.kongol96AxeCorrector(rig,slot3,slot8,activeStudioPose,studioPoseBlend));
  }
  public FieldPartyRigSkin rig(){return rig;}
  // PS1 transform bytes for DRGN23.BIN/284/211, first key.
  private static final String HORIZONTAL_SPEAR_KEY="8150bdc049676da4127aa2c1cadf0de586f4da72704faf4ae7fd1eaf776eb022";
  private Keyframe0c[] horizontalSpearLastKey;
  private boolean horizontalSpearKeyMatches;
  private PoseStudioFieldPose horizontalSpearPose;
  private boolean horizontalSpearActive;
  private float studioRestFloor;
  private final Vector3f horizontalWeaponOrigin=new Vector3f();

  void loadHorizontalSpearPose(Path poseFile,Spec spec)throws Exception {
    final var pose=PoseStudioFieldPose.load(poseFile,rig,spec.sourceSha());
    if(pose.weapon()==null)throw new IllegalArgumentException("Horizontal spear pose needs a weapon transform");
    final var corrector=pose.fullPoseCorrector(rig);
    studioRestFloor=Float.POSITIVE_INFINITY;
    final float[] vertices=mesh.vertices();
    for(int i=1;i<vertices.length;i+=16)studioRestFloor=Math.min(studioRestFloor,vertices[i]);
    rig.setFinalCorrector((skin,mappings,model)->{
      if(horizontalSpearActive)corrector.correct(skin,mappings,model);
    });
    horizontalSpearPose=pose;
  }

  private boolean matchesHorizontalSpearKey(Model124 model) {
    if(model.currentKeyframe_94!=0||model.subFrameIndex!=0||model.keyframes_90==null||model.keyframes_90.length==0)return false;
    final var key=model.keyframes_90[0];
    if(key.length!=23)return false;
    if(horizontalSpearLastKey!=key){
      final var bytes=ByteBuffer.allocate(key.length*12).order(ByteOrder.LITTLE_ENDIAN);
      final float angleUnit=psxDegToRad(1);
      for(final var part:key){
        bytes.putShort((short)Math.round(part.rotate_00.x/angleUnit));
        bytes.putShort((short)Math.round(part.rotate_00.y/angleUnit));
        bytes.putShort((short)Math.round(part.rotate_00.z/angleUnit));
        bytes.putShort((short)part.translate_06.x);
        bytes.putShort((short)part.translate_06.y);
        bytes.putShort((short)part.translate_06.z);
      }
      try{
        horizontalSpearKeyMatches=HORIZONTAL_SPEAR_KEY.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.array())));
      }catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
      horizontalSpearLastKey=key;
    }
    return horizontalSpearKeyMatches;
  }

  boolean setHorizontalSpearActive(Model124 model,boolean active) {
    boolean wasActive=horizontalSpearActive;
    horizontalSpearActive=active&&horizontalSpearPose!=null&&matchesHorizontalSpearKey(model);
    if(!wasActive&&horizontalSpearActive)horizontalWeaponOrigin.set(Float.NaN);
    return horizontalSpearActive;
  }

  void offsetStudioWeapon(Vector3f position) {
    if(!horizontalSpearActive)return;
    if(!horizontalWeaponOrigin.isFinite()){
      final int hips=rig.jointIndex("Hips");
      final var pivot=rig.pivotOf(hips);
      final var transform=new MV();
      rig.jointWorld(hips,new MV(),transform);
      final var nativeHips=transform.transform(new Vector3f(pivot)).add(transform.transfer);
      final var offset=horizontalSpearPose.rootOffset();
      final float scale=rig.scale();
      float nativeFloor=Float.NEGATIVE_INFINITY;
      final float[] vertices=mesh.vertices();
      for(int i=1;i<vertices.length;i+=16)nativeFloor=Math.max(nativeFloor,vertices[i]);
      horizontalWeaponOrigin.set(nativeHips.x-(pivot.x+offset.x)*scale,
        nativeFloor+studioRestFloor*scale,nativeHips.z+(pivot.z+offset.z)*scale);
    }
    position.add(horizontalWeaponOrigin);
  }

  public PoseStudioFieldPose studioPose(){return horizontalSpearActive?horizontalSpearPose:activeStudioPose[0]!=null?activeStudioPose[0]:studioPose;}
  public float studioPoseBlend(){return horizontalSpearActive?1f:studioPoseBlend[0];}
  public void setGrip(String hand,String[] fingers,float[] curlDegrees){if(rig==null)throw new IllegalArgumentException("Grip needs the rig pose");rig.setGrip(hand,fingers,curlDegrees);}
  public void setGrips(String[] hands,String[] fingers,float[] curlDegrees){if(rig==null)throw new IllegalArgumentException("Grip needs the rig pose");rig.setGrips(hands,fingers,curlDegrees);}
  public int jointIndex(String name){return rig==null?-1:rig.jointIndex(name);}
  /** World matrix of a rig joint from the latest rendered pose (native, corrected, or authored/blended palette); false before any pose is applied or on non-RigV3 meshes. */
  public boolean jointWorld(int joint,Model124 model,MV out){if(rig==null||joint<0||!poseReady)return false;GsGetLw(model.coord2_14,root);rig.jointWorld(joint,root,out);return true;}
  public void setPlant(boolean on){if(rig!=null)rig.setPlant(on);}
  private AlbertCapeCorrection albertCape;
  private Keyframe0c[][] lastCapeClip;
  private boolean capeClipMatches;

  boolean matchesAlbertCapeCue(Model124 model){
    if(rig==null)return false;
    if(lastCapeClip!=model.keyframes_90){
      lastCapeClip=model.keyframes_90;
      capeClipMatches=AlbertCapeCorrection.matches(model);
    }
    return capeClipMatches;
  }

  public void update(Model124 model){update(model,false);}

  void update(Model124 model,boolean repairCape){
    palSource=-1;
    blendLeft=0;
    final float[] vertices=mesh.vertices();
    if(repairCape&&albertCape==null)albertCape=new AlbertCapeCorrection(rig,model);
    if(rig!=null){rig.apply(model,vertices);poseReady=true;}
    else{skin.apply(model,vertices);poseReady=false;}
    if(repairCape)albertCape.apply(rig,model,vertices);
    mesh.update();
  }
  /** Test-only (Pose Lab): draw with the battle renderer path (plain triangles, QueuedModelStandard) instead of the field PS1 path (adjacency mesh, QueuedModelTmd with the field screen offset). Default false: the field is unchanged. Set before any model is created. */
  public static volatile boolean standardRender;
  private final org.joml.Matrix4f standardWorld=new org.joml.Matrix4f();
  public void queue(Model124 model){GsGetLw(model.coord2_14,root);
    if(standardRender){standardWorld.set(root).setTranslation(root.transfer);legend.game.combat.trellis.HdLighting.queueStandard(RENDERER,object,standardWorld,root).texture(texture,0).depthOffset(HdRenderContext.depthOffset(model));return;}
    HdRenderContext.applyLegacyTmd(RENDERER.queueModel(object,root,QueuedModelTmd.class).texture(texture,0),model);}
  public void delete(){object.delete();texture.delete();}
}
