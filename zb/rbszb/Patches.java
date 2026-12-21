package rbszb;

import me.zed_0xff.zombie_buddy.Patch;
import org.lwjgl.util.vector.Matrix4f;
import org.lwjgl.util.vector.Quaternion;
import zombie.characters.IsoGameCharacter;
import zombie.core.skinnedmodel.animation.AnimationPlayer;
import zombie.core.skinnedmodel.model.Model;
import zombie.core.skinnedmodel.model.ModelInstance;
import zombie.core.skinnedmodel.model.SkinningData;
import zombie.core.skinnedmodel.model.jassimp.ProcessedAiScene;
import zombie.core.skinnedmodel.population.ClothingItem;
import zombie.core.skinnedmodel.visual.HumanVisual;
import zombie.core.skinnedmodel.visual.ItemVisual;
import zombie.core.skinnedmodel.visual.ItemVisuals;

/**
 * Real Body Shape's eleven game hooks as ZombieBuddy patches (Byte Buddy advice: the code below is copied into the game
 * method, before or after its own). They call the same RBSHook functions the classpath patch calls, so both builds do
 * exactly the same; the first one of these that runs marks the JVM and the classpath copy steps aside (RBSHook.zbMark).
 * strictMatch: only the overload whose parameter types are the @Argument types below.
 */
public final class Patches {
    private Patches() {}

    @Patch(className = "zombie.core.skinnedmodel.ModelManager", methodName = "getBodyModel", strictMatch = true)
    public static class BodyModel {
        @Patch.OnExit
        public static void exit(@Patch.Argument(0) IsoGameCharacter chr, @Patch.Return(readOnly = false) Model ret) {
            RBSHook.zbMark();
            ret = (Model) RBSHook.afterBodyModel(chr, ret);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.visual.HumanVisual", methodName = "getModel", strictMatch = true)
    public static class VisualModel {
        @Patch.OnExit
        public static void exit(@Patch.This Object visual, @Patch.Return(readOnly = false) Model ret) {
            RBSHook.zbMark();
            ret = (Model) RBSHook.afterVisualModel(visual, ret);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.animation.AnimationPlayer", methodName = "getSkinTransforms", strictMatch = true)
    public static class SkinTransforms {
        @Patch.OnExit
        public static void exit(@Patch.This Object player, @Patch.Argument(0) SkinningData data,
                                @Patch.Return(readOnly = false) Matrix4f[] ret) {
            RBSHook.zbMark();
            ret = (Matrix4f[]) RBSHook.afterSkinTransforms(player, data, ret);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.animation.AnimationPlayer", methodName = "UpdateSkinTransforms", strictMatch = true)
    public static class UpdateSkin {
        @Patch.OnExit
        public static void exit(@Patch.This Object player) {
            RBSHook.zbMark();
            RBSHook.afterUpdateSkinTransforms(player);
        }
    }

    // the model-space pose just made (updateAnimation_StandardAnimation calls UpdateSkinTransforms right after): a
    // player's height goes in here, before other mods' layers that read the pose at UpdateSkinTransforms' entry
    // (Escape From Zomboid Firearms aims the weapon at Viewpoint's eye from the head there - L, 2026-12-05)
    @Patch(className = "zombie.core.skinnedmodel.animation.AnimationPlayer", methodName = "updateModelTransforms", strictMatch = true)
    public static class ModelTransforms {
        @Patch.OnExit
        public static void exit(@Patch.This Object player) {
            RBSHook.zbMark();
            RBSHook.afterModelTransforms(player);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.animation.AnimationPlayer", methodName = "transformRootChildBones", strictMatch = true)
    public static class RootChildBones {
        @Patch.OnExit
        public static void exit(@Patch.This Object player, @Patch.Argument(0) String bone, @Patch.Argument(1) Quaternion rotation) {
            RBSHook.zbMark();
            RBSHook.afterRootChildBones(player);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.advancedanimation.AnimatedModel", methodName = "getAnimationPlayer", strictMatch = true)
    public static class AnimatedPlayer {
        @Patch.OnExit
        public static void exit(@Patch.This Object model, @Patch.Return AnimationPlayer ret) {
            RBSHook.zbMark();
            RBSHook.afterAnimatedPlayer(model, ret);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.ModelManager", methodName = "newAdditionalModelInstance", strictMatch = true)
    public static class AdditionalModel {
        @Patch.OnEnter
        public static void enter(@Patch.Argument(value = 0, readOnly = false) String mesh, @Patch.Argument(1) String tex,
                                 @Patch.Argument(2) IsoGameCharacter chr, @Patch.Argument(3) AnimationPlayer ap,
                                 @Patch.Argument(value = 4, readOnly = false) String shader) {
            RBSHook.zbMark();
            mesh = (String) RBSHook.additionalMesh(mesh, chr);
            shader = (String) RBSHook.additionalShader(shader, mesh, chr);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.advancedanimation.AnimatedModel", methodName = "addClothingItem", strictMatch = true)
    public static class AnimatedClothing {
        @Patch.OnEnter
        public static void enter(@Patch.This Object model, @Patch.Argument(0) ItemVisual itemVisual,
                                 @Patch.Argument(1) ClothingItem clothingItem) {
            RBSHook.zbMark();
            RBSHook.enterClothing(model);
        }

        @Patch.OnExit(onThrowable = Throwable.class)
        public static void exit() {
            RBSHook.exitClothing();
        }
    }

    @Patch(className = "zombie.core.textures.SmartTexture", methodName = "calculate", strictMatch = true)
    public static class SmartCalculate {
        @Patch.OnEnter
        public static void enter(@Patch.This Object smart) {
            RBSHook.zbMark();
            RBSHook.beforeSmartCalculate(smart);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.model.ModelMesh", methodName = "onLoadedX", strictMatch = true)
    public static class MeshLoadedX {
        @Patch.OnEnter
        public static void enter(@Patch.This Object mesh, @Patch.Argument(0) ProcessedAiScene scene) {
            RBSHook.zbMark();
            RBSHook.beforeMeshLoadedX(mesh);
            RBSHook.meshScene(mesh, scene);
        }

        // also when the game's load threw: its stand-in SkinningData comes off the mesh (KeepSkeleton)
        @Patch.OnExit(onThrowable = Throwable.class)
        public static void exit(@Patch.This Object mesh) {
            RBSHook.afterMeshLoadedX(mesh);
        }
    }

    /**
     * A model file of ours reloaded during play: loaded into a stand-in and swapped in whole, never emptied first
     * (SeamlessReload; the character blinked for a few frames on each rebuild). true from enter = the game's reload is
     * skipped (skipOn: Byte Buddy's OnNonDefaultValue).
     */
    @Patch(className = "zombie.asset.AssetManager", methodName = "reload", strictMatch = true)
    public static class AssetReload {
        @Patch.OnEnter(skipOn = true)
        public static boolean enter(@Patch.This Object mgr, @Patch.Argument(0) zombie.asset.Asset asset,
                                    @Patch.Argument(1) zombie.asset.AssetManager.AssetParams params) {
            RBSHook.zbMark();
            return RBSHook.beforeAssetReload(mgr, asset, params);
        }
    }

    /**
     * The game 42.23+ (mod storage): a mod can no longer write into its own folder, and the game loads models only from
     * mods' folders. Our Lua writes the shapes it builds as "rbs_built/&lt;mod id&gt;/&lt;path&gt;" through its mod storage;
     * those go where getModFileWriter put them (ModFiles: only our mods, only their model files) and the game's writer
     * is skipped; every other name is the game's as usual. An older game has no ModStorage: this never applies there.
     * Only String / Object / LuaFileWriter in the signatures (all in every game version).
     */
    @Patch(className = "zombie.Lua.ModStorage", methodName = "writer", strictMatch = true)
    public static class StorageWriter {
        @Patch.OnEnter(skipOn = true)
        public static boolean enter(@Patch.This Object storage, @Patch.Argument(0) String name) {
            return ModFiles.storageWriterEnter(storage, name);
        }

        @Patch.OnExit
        public static void exit(@Patch.Return(readOnly = false) zombie.Lua.LuaManager.GlobalObject.LuaFileWriter ret) {
            Object w = ModFiles.storageWriterTaken();
            if (w != null) ret = (zombie.Lua.LuaManager.GlobalObject.LuaFileWriter) w;
        }
    }

    /**
     * The game looking a file up by its path: another mod's copy of one of the game's pieces that our Lua built for the
     * body (FileRedirect: only the .x paths the fit file lists, only while our built file is there) comes from Real Body
     * Shape's folder; every other answer stays the game's. Runs for every file the game looks up: FileRedirect's first
     * test is a few string checks.
     */
    @Patch(className = "zombie.ZomboidFileSystem", methodName = "getString", strictMatch = true)
    public static class FileLookup {
        @Patch.OnExit
        public static void exit(@Patch.Argument(0) String name, @Patch.Return(readOnly = false) String ret) {
            ret = FileRedirect.lookedUp(name, ret);
        }
    }

    /**
     * Not the game's: Project Viewpoint (another ZombieBuddy mod) reading one of its shader files - its model.vert gets
     * our soft body (ViewpointShader). Without Viewpoint the class never loads and this does nothing.
     */
    @Patch(className = "viewpoint.platform.Shaders", methodName = "read", strictMatch = true)
    public static class ViewpointShaderRead {
        @Patch.OnExit
        public static void exit(@Patch.Argument(0) String name, @Patch.Return(readOnly = false) String ret) {
            ret = RBSHook.viewpointShader(name, ret);
        }
    }

    @Patch(className = "zombie.core.skinnedmodel.model.ModelInstanceTextureCreator", methodName = "init", strictMatch = true)
    public static class TextureCreatorInit {
        @Patch.OnExit
        public static void exit(@Patch.This Object creator, @Patch.Argument(0) HumanVisual visual,
                                @Patch.Argument(1) ItemVisuals items, @Patch.Argument(2) ModelInstance modelInstance) {
            RBSHook.zbMark();
            RBSHook.afterTextureCreatorInit(creator);
        }
    }
}
