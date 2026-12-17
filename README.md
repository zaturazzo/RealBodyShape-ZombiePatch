# Real Body Shape – patch (zombie bodies, head look, soft body physics)

Unofficial companion for the Steam Workshop mod **[Real Body Shape](https://steamcommunity.com/sharedfiles/filedetails/?id=3830730496)**
(Project Zomboid Build 42, Windows).

> **The game updated to a new version (like 42.22 to 42.23)?** The patch is made from the game's own files on your PC,
> so it has to be installed again: get the newest download from the **Releases** page and run `install.bat`. Updates
> of the *mod* need no new download. If the game closes right as it starts after an update, this is why.
> With ZombieBuddy you don't need to do any of this (see below).

The mod reshapes your character with its weight, diet and exercise. Since the game's 42.23 update a mod can no longer
write the body's files by itself, so **from 42.23 on the body needs this patch (v6.17 or newer) or the ZombieBuddy
one**; before 42.23 the mod does it alone. Other things cannot be done from Lua at all, and the patch adds them:

- **Zombie bodies:** the engine shares one body mesh between the player and all zombies, so without the patch every
  zombie copies your character's shape. With it, **each zombie and each corpse gets its own body (thin, normal, fat
  or obese) and its own height**, and its clothes fit that body.
- **Head look (v6):** your character turns their head toward the nearest zombie in sight, and zombies chasing you
  look at you. Left standing still for two minutes, your character looks up at the camera.
- **Soft body physics (v6):** bellies, bust, buttocks and backpacks bounce as characters move, characters breathe,
  bodies shake when hit. Since v6.5, bags, packs, canteens, chest rigs and armour stay stiff: they sway but do not
  bounce like the body, and chest armour and chest rigs hold the bust and the belly.
- **Missing limbs (v5):** hands, forearms, arms and legs really go missing for the optional *Zombie Dismemberment*
  mod.
- **Other mods' clothes (v6.7):** with the optional mod *Real Body Shape - Other Mods' Clothes* on, 3D clothes the mod has no data
  for (most often from clothing mods) grow and shrink with your character too, roughly.
- **Other players in multiplayer (v6.7):** each player's weight is passed on through the server, and the other
  players get the body nearest to it (thin, normal, fat or obese, the zombies' bodies), clothes that follow it and a
  belly that bounces by their weight. Before, everyone of your sex wore your own shape.
- **Hair sway (v6.8):** with the optional mod *Real Body Shape - Hair Sway* (in the Workshop item from 0.3.9), the
  loose ends of its hairstyles sway as your character walks, runs and turns, and hang with gravity.
- **Animations carry on (v6.8):** when the body changes with weight and the game reloads the model, the animations
  go on instead of starting over (no jerk, no stuck sitting pose).
- **Sandbox options (v6.8, mod 0.3.9+):** Zombie Bodies takes its chances (by sex and by line of work) and its
  heights from the Sandbox options.
- **Two-handed grip (v6.8):** with a two-handed melee weapon the left hand stays on the handle while swinging: the
  game's swings (shared with the bat) let it slip off, up to 15 cm. The grip is taken from the guard stance and the
  left arm bent back to it during the attack; where a swing reaches further than the arm can, it lets go as before.
- **Fixes (v6.8):** a zombie stretched to a giant height when another mod updated its pose more than once; zombies
  changing body, height or clothes when they died; far zombies scrunched into a ball with heavy lag since Project
  Viewpoint's latest update (in Viewpoint's first / third person views the bounce and the hair sway don't show: it
  draws characters with its own shader); a piece of clothing the mod reshapes that another mod replaces with its own
  file (the game loads a .fbx before a .x - Tomb's Player Body - Compatibility's trousers, shorts and skirt) did not
  grow at all - it now gets the rough fit.
- **Room in clothes (v6.9, mod 0.3.10+):** in Options > Mods > Real Body Shape the player gives clothes more room over
  any part where skin shows through (chest, back, arms, belly, waist, hips, buttocks, thighs, calves; in mm, one set
  per body). Every worn piece moves out over that part. Tops worn over trousers or a skirt stay over them, and
  webbing, fanny packs and the canteen go along; the canteen moves as a whole. Clothes made for the body worn (Tomb's
  own on Tomb's Player Body) keep their fit.
- **NPC companions (v6.9, mod 0.3.10+):** companions that NPC mods make out of zombies keep one body and one height
  (taken from their looks, kept when the mod spawns them again), and their weight can follow what they eat through
  the mod's Lua. An NPC mod may also pick the body itself with the ModData key `RBS_BodyVariantSet` (0-3).
- **Cut limbs (v6.9, mod 0.3.10+):** with Zombie Dismemberment, a hit in single player can take off a zombie's hand,
  forearm, arm or leg (chances by kind of weapon in the Sandbox options); the patch hides the part.
- **Also in v6.9:** belts, holsters, pouches and straps from other mods sit closer to the body; the head looks ahead
  while the player does something and glances at a companion when no zombie is in sight; the Hair Sway hairstyles
  show in the character creation and info previews; on Tomb's Player Body, other mods' clothes grow the way Tomb's
  body does.
- **Install once (v6.11):** the patch's code now ships inside the Real Body Shape Workshop item
  (`RealBodyShape/42/media/java/rbs_core.jar`), and `install.bat` lists it on the game's classpath together with a
  folder of the game's patched classes (`%USERPROFILE%\Zomboid\RealBodyShape\patch`, made from the player's own
  `projectzomboid.jar`). A Real Body Shape update brings the new code with the item; when it needs different changes
  to the game's classes, the patch remakes the folder in the background as the game starts and uses it from the next
  start. Without the item, the copy of the code kept in the folder runs. `install.bat` is needed again after a
  **game** update, with the newest download (see section 5).
- **Game 42.23 (v6.17, mod 0.4.9+):** your body and clothes follow your weight again on the game's 42.23 version. That
  version took away the way mods wrote their model files; the patch now puts Real Body Shape's own model files (and
  nothing else) into the mod's folder, as before. Already on v6.11 and the game starts? Nothing to download: let Steam
  update the mod, start the game, close it and start it again once (the mod tells you when). Also: the patch's folder
  is now replaced as the game closes, not while it runs (that could close the game on the first start after a mod
  update), and it is always made new, so nothing of an older game version stays in it.
- **Arms of a heavy body (v6.11, mod 0.4.0+):** each frame, the elbow, forearm, wrist and hand are compared with the
  trunk's outline at the character's weight, and the upper arm turns out about the shoulder by what is missing, plus
  the clothes under the arm. No turn when both hands are together or rest on the trunk's front or back (folded arms, a
  hand on the belly). What a hand holds turns with it.
- **Also in v6.11:** other mods' clothes follow the mod's new body shapes (per sex: the female model counts as a
  lighter woman); NPC companions get 14 body sizes from the 4 zombie bodies; room for one piece -3 .. +5 cm; a
  character keeps its old body until the new file has loaded; a reloaded body no longer empties the skeleton the
  animations share (the first world load after making a man could hang with some ragdoll mods).

> **Using ZombieBuddy?** You do not need this download. The Workshop item contains the same patch as a ZombieBuddy
> Java mod: enable **Real Body Shape - zombie patch through ZombieBuddy** in the mod list and you are done
> (ZombieBuddy asks once to allow its jar). With both installed, the ZombieBuddy one is used and this one steps aside.

| | Mod only | Mod + patch |
|---|---|---|
| Player body follows weight, diet, exercise | before game 42.23 only | yes (game 42.23: v6.17, mod 0.4.9+) |
| Vanilla 3D clothes, shoes, bags follow the body | before game 42.23 only | yes (game 42.23: v6.17, mod 0.4.9+) |
| Other mods' 3D clothes (no data in the mod) | keep their size | follow the body roughly (v6.7, mod 0.3.8+, the optional mod Real Body Shape - Other Mods' Clothes on) |
| Women's floor-sitting poses | yes | yes, and skirts lie over the lap |
| Head look | no | your character looks at zombies in sight; zombies chasing you look back |
| Soft body physics | no | bellies, bust, buttocks, backpacks, breathing, hits |
| Zombies | copy the player's shape | own shape (4 variants) and height per zombie |
| Other players (multiplayer) | the same sex as you: your shape | the variant nearest their weight (v6.7, mod 0.3.8+) |
| Corpses | copy the player's shape | keep the zombie's own shape |
| Dismembered zombies (optional mod) | blood + crawling only | limbs really missing, clothes included, on corpses too |

---

## 1. Requirements

- Windows, Steam version of Project Zomboid **Build 42** (developed on 42.21).
- The **Real Body Shape** Workshop item, version **0.3.4 or newer** (the physics needs the shader it ships; 0.3.9 for the hair sway and the Sandbox options; **0.4.9 for game 42.23**). It
  contains four mods: **Real Body Shape**, **Real Body Shape - Zombie Bodies** (zombie body variants and heights),
  **Real Body Shape - Zombie Dismemberment** (optional: missing limbs) and **Real Body Shape - zombie patch through
  ZombieBuddy** (only for ZombieBuddy users, see above). With this download, enable the first two, and the third if
  you want it.
- **No Java installation needed** – the patch uses the Java runtime that comes with the game (`jre64` folder).
- Singleplayer, and multiplayer for the other players' bodies (v6.7, see the FAQ). The patch only changes what your
  own game draws; every player who wants to see it needs it on their PC.

## 2. Install – step by step

1. Download `RealBodyShapeZombiesPatch-vN.zip` from the **Releases** page and extract it anywhere
   (for example `Desktop\RBS-patch\`). You get:
   ```
   install.bat      uninstall.bat      status.bat      rbs.bat      rbs_agent.jar      README.md
   ```
2. **Close Project Zomboid** (the launcher config is only read when the game starts).
3. Double-click **`install.bat`**. A console window shows what happens:
   ```
   game     : D:\SteamLibrary\steamapps\common\ProjectZomboid
   patched  : zombie/core/skinnedmodel/ModelManager (... bytes)
   ...        (nine classes on game 42.23; on an older game one line says "skipped")
   verified : ... (the same classes)
   written  : C:\Users\<you>\Zomboid\RealBodyShape\patch.new (... files)
   in place : C:\Users\<you>\Zomboid\RealBodyShape\patch
   our code : ...\workshop\content\108600\3830730496\...\rbs_core.jar (the Workshop item: updated by Steam)
   launcher : ...rbs_core.jar + C:/Users/<you>/Zomboid/RealBodyShape/patch added first in "classpath" of D:\...\ProjectZomboid64.json
   backup   : D:\...\ProjectZomboid64.json.rbs_backup
   DONE. Start the game, enable the mods 'Real Body Shape' and 'Real Body Shape - Zombie Bodies' (+ 'Zombie Dismemberment' if you like), then check console.txt for '[RBS hook] ready'.
   ```
   The script finds the game through Steam (registry + `libraryfolders.vdf`). If it prints
   `Project Zomboid folder not found`, run it with the folder as argument from a command prompt:
   ```
   install.bat "D:\SteamLibrary\steamapps\common\ProjectZomboid"
   ```
   Updating from an older version: just run the new `install.bat`, it replaces the old entry.
4. Start the game, in *Mods* enable *Real Body Shape* and *Real Body Shape - Zombie Bodies* (and
   *Real Body Shape - Zombie Dismemberment* if you want missing limbs), load your save.
5. Walk around: zombies now come in different builds and heights, and your character looks at the ones in sight.

### What exactly was changed on your PC
- `%USERPROFILE%\Zomboid\RealBodyShape\patch` – created. It contains the game classes patched
  **on your machine from your own `projectzomboid.jar`**, the other classes of the same packages unchanged, and a copy
  of the small hook (`rbs/*.class`). Nothing of the game is included in the download itself.
- `<game>\ProjectZomboid64.json` – two entries added first in `"classpath"` (the Workshop item's `rbs_core.jar` and that folder). The original file is kept as
  `ProjectZomboid64.json.rbs_backup`. Nothing else in the game folder is touched.

## 3. Check that it is active

Open `%USERPROFILE%\Zomboid\console.txt` after loading a save and look for:
```
[RBS hook] ready (classpath) v6.7 - zombies and corpses use RBS_Zombie*_{Thin,Normal,Fat,Obese} model scripts; game classes match the patch source
[RBS hook] config: enabled=true thin/normal/fat/obese=15/55/22/8
[RBS hook] jiggle config: enabled=true strength=50% players=true (from 82 kg) bust=60% bags=100% limbs=100% breathing=100% hits=100% buttocks=100% underwear only x1.30
[RBS hook] height config: enabled=true spread=+/-15.0%
[RBS hook] head look config: enabled=true range=8 tiles, zombies=true
[RBS hook] limbs config: enabled=true hand/forearm/arm/legs/one-leg=2.0/1.0/1.5/0.8/1.2 %
[RealBodyShape] zombie bodies: patch active (classpath), Zombie Bodies mod on, config enabled, heights +/-15%, soft bellies 50%, players from 82 kg
[RealBodyShape] dismembered zombies: mod on
```
(the `limbs` lines only appear with the *Zombie Dismemberment* mod enabled. With the ZombieBuddy mod instead, the
lines say `zombiebuddy` instead of `classpath`; with both, `this classpath copy steps aside` follows.)
`status.bat` shows the same information without starting the game (launcher entry, jar, whether the patch still
matches the installed game version, mod found).

## 4. Settings

Everything is set in the Real Body Shape mod, file `RealBodyShape.lua`. For a Workshop-installed mod it is at
`<Steam>\steamapps\workshop\content\108600\3830730496\mods\RealBodyShape\42\media\lua\client\RealBodyShape.lua`
(Workshop updates overwrite it, so keep a note of your values). The mod writes the values to
`%USERPROFILE%\Zomboid\Lua\RealBodyShape_*.txt` every time a save is loaded and the patch re-reads those files within
a few seconds, so changes apply without restarting the game.

```lua
-- zombie mix: relative weights (they do not have to add up to 100); enabled = false switches zombie bodies off
RealBodyShape.ZOMBIES = { enabled = true, thin = 15, normal = 55, fat = 22, obese = 8 }
-- zombie heights: spread = percent taller / shorter at the extremes (bell-shaped: most stay within a third of it)
RealBodyShape.HEIGHT = { enabled = true, spread = 15 }
-- soft body physics, in percent (0 = that part off): strength = bellies of fat zombies and of players over
-- player_from kg; limbs = buttocks / thighs / upper arms with the belly; bust; bags on the back; breathing (players);
-- hits = a shake when hit or falling; butt = women players' buttocks (bounce at any weight);
-- underwear = bust / buttocks with only underwear (or nothing) on them (130 = x1.3)
RealBodyShape.JIGGLE = { enabled = true, strength = 50, players = true, player_from = 82,
                         limbs = 100, bust = 60, bags = 100, breathing = 100, hits = 100, butt = 100, underwear = 130 }
-- head look: range in tiles; zombies = zombies chasing you look at you;
-- idle = seconds standing still before your character looks at the camera (0 = off)
RealBodyShape.LOOK = { enabled = true, range = 8, zombies = true, idle = 120 }
-- 3D clothes the mod has no data for (other mods' clothes): follow the body roughly while the optional mod
-- Real Body Shape - Other Mods' Clothes is on (enabled = false switches it off anyway); skip = models never stretched,
-- on the player or on zombies: a file name or the end of its path, as the console names it ("rough fit: <path>: ...")
RealBodyShape.ROUGH = { enabled = true, skip = {} }
```

Each zombie's variant and height are derived from how it looks (skin, body hair, hair, beard, hair colour - the
things the game saves with a corpse), which is why a corpse keeps the body its zombie had, also after reloading the
save.

### Head look
- Only zombies you can see on screen count: no hints about zombies behind walls, and zombies playing dead or
  sitting against a wall are never looked at (that would give them away).
- Looks down at crawlers. While aiming a gun your character watches the zombie in the line of fire, with a melee
  weapon raised a wider arc, and still glances at a zombie close beside them. Hair, hats and glasses turn with the
  head.
- Only the neck and head turn: the arms stay with the body, so a weapon stays in your hands (since v6.7).
- The head is left to the game in vehicles, asleep, climbing, lying down and when the game turns it itself.
- Looks only: what your character can see in the game does not change.
- Zombies that are chasing you turn their heads to you; the ones that have not noticed you don't.
- Standing still for two minutes (not walking, turning, aiming, sitting or doing an action, no zombie in sight),
  your character looks up at the camera. Any move hands the head back. Facing away from the camera, they don't turn.

### Other mods' clothes (v6.7)
- Turn on the optional mod *Real Body Shape - Other Mods' Clothes (needs the patch)* in the mod list.
- Real Body Shape reshapes the game's 3D clothes, and the ones it has data for, piece by piece. Others (most often
  from clothing mods) used to keep their original size on a fat or thin character. With the patch they follow the
  body roughly: the part of a piece on each bone is stretched or shrunk like the body around that bone.
- It is an approximation: a piece can sit a little loose or a little tight in places, and on a very heavy character
  a bit of skin can show at the crotch or the inner thighs.
- Your character only, and only on the game's body (not on another mod's body, e.g. a child's). Hair, beards and
  bags carried in the hand stay as they are. Pieces the mod has data for are left to the mod.
- Needs Real Body Shape 0.3.8 or newer: it tells the patch your shape and which pieces it has data for.
- A piece in its own space (a model file a hundred times smaller, another up axis) is converted to the game's, for
  zombies' clothes too. A piece rigged unlike the game's skeleton, or one without data that reaches more than about
  55 cm beyond the body (wings, capes, big props), is left as it is; the console says which and why.

## 4b. Dismembered zombies (optional, patch v5 or newer)

Enable the third mod of the Workshop item, **Real Body Shape - Zombie Dismemberment**. A small, fixed share of
zombies is then missing a hand, a forearm, a whole arm or one/both legs, with blood on the stump. Legless and
one-legged zombies crawl and never get up again; corpses keep the injuries. Who misses what is derived from the
zombie's looks, so it is the same zombie every time you meet it.

| Injury | Default share of all zombies |
|---|---|
| Hand missing | 2.0 % |
| Forearm missing (from the elbow) | 1.0 % |
| Whole arm missing | 1.5 % |
| Both legs missing (crawls) | 0.8 % |
| One leg missing (crawls) | 1.2 % |

The rates live in that mod's `RealBodyShapeLimbs.lua` (`RealBodyShape.LIMBS`); `enabled = false` switches the
feature off. The mod writes `%USERPROFILE%\Zomboid\Lua\RealBodyShape_limbs.txt` and the patch re-reads it within a
few seconds. Without the patch the mod still paints the blood and makes the legless ones crawl, but the limbs stay
visible. Zombies that look identical (same outfit, hair, skin and hair colour) share the same injuries - expected.

## 5. After a game update

When the **game** gets a new version, install the patch again: **get the newest download from the Releases page, close
the game and run `install.bat`.** The patch holds copies of the game's own classes, made on your PC from the version
you had, and they have to match the version you have now. What you see until then is one of these:

- The game closes right as it starts (as with 42.22 to 42.23). Nothing is broken: run the new `install.bat`, or delete
  the folder `Zomboid\RealBodyShape` in your user folder to play without the patch for now.
- The game starts and the patch is gone: Steam rewrote `ProjectZomboid64.json`.
- The game starts and the patch still works: it noticed the new version and remakes its folder by itself, in use from
  the next start (v6.17).

Use the newest download rather than an old one you kept: an older `install.bat` can leave classes of the last game
version in the folder. `status.bat` says `STALE` when the patch does not match the game. If the game's internals
changed too much, `install.bat` stops with a clear error and nothing is installed; a new version of the patch will follow.

An update of the **mod** (Real Body Shape on the Workshop) needs no new download.

## 6. Uninstall

Close the game and run **`uninstall.bat`**. It removes the classpath entry; the game starts exactly as before.
The folder `%USERPROFILE%\Zomboid\RealBodyShape\` can stay or be deleted. If something ever goes wrong you can also
restore `ProjectZomboid64.json.rbs_backup` by hand.

## 7. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Project Zomboid folder not found` | Non-Steam install or unusual library path. Run `install.bat "<game folder>"`. |
| `ERROR: the JVM rejected the patched class ...` | Unsupported game version. Nothing was installed – report the game version. |
| `class ... not found in projectzomboid.jar` | Same: the game changed; wait for a patch update. |
| The game closes right at the start after a game update | The patch was made for the version before. Get the newest download and run `install.bat`, or delete the folder `Zomboid\RealBodyShape` in your user folder to play without the patch. |
| Zombies have their own heights, but your body and clothes don't change (game 42.23) | The patch or the mod is older than the game needs: patch v6.17 and Real Body Shape 0.4.9 or newer. After an update, start the game, close it and start it once more. |
| `the patch folder ... could not be replaced` | The game is still running. Close it and run `install.bat` again. |
| The game closes right at the start, `console.txt` says "signer information" | The patch is older than v6.6 and the game is 42.22.2 or newer. Run `install.bat` from v6.6, or delete the folder `Zomboid\RealBodyShape` in your user folder to play without the patch. |
| Game does not start after install | Run `uninstall.bat` (or restore the `.rbs_backup`). Then post `console.txt`. |
| No `[RBS hook]` lines in `console.txt` | The game was started before `install.bat` finished, or the launcher was reset by a game update. Run `status.bat`, then `install.bat`. |
| `uninstall.bat` of v5 said `nothing to change` | ZombieBuddy's installer rewrites `ProjectZomboid64.json` with the classpath on one line, which v5 could not edit. Use the `uninstall.bat` of v6. |
| `[RBS hook] jiggle: shader RBSJiggle not found` | The Real Body Shape mod is older than 0.3.4. Update it (Workshop). |
| `[RBS hook] WARNING model script RBS_Zombie... not found` | The mod *Real Body Shape - Zombie Bodies* is not enabled. |
| `[RBS hook] WARNING the game's classes changed ... STALE` | Game updated while the old folder stayed in the launcher. Get the newest download and run `install.bat`. |
| Zombies still look like the player | Check the console lines in section 3; corpses created before the patch keep their old look until redrawn. |
| Skeleton zombies unchanged | Intended – skeletons use their own mesh. |

## 8. How it works (technical)

- The engine picks the shared mesh in two places: `ModelManager.getBodyModel(IsoGameCharacter)` for living
  characters and `HumanVisual.getModel()` for corpses drawn by `DeadBodyAtlas`. Neither can be changed from Lua.
- `install.bat` runs `rbs.MakePatch` on the game's `jre64`. It reads the target classes from **your**
  `projectzomboid.jar`, renames each target method to `…$rbs` and adds a new method with the original name whose
  only body is a call to `rbs.RBSHook` (which calls the original). The new body has no branches, so no StackMapTable
  is needed and the JVM verifier accepts it; the installer defines the patched classes in a throw-away class loader
  to prove it before writing anything.
- The patch folder (patched classes, the rest of their packages, a copy of the hook) is listed **first** in the
  launcher's classpath, after the Workshop item's `rbs_core.jar` (the hook), so the JVM loads these copies instead of
  the game's – nothing in the game folder is modified.
- **Game 42.23 (v6.17):** `getModFileWriter` is gone, and what a mod writes through its mod storage is never searched for
  models. `ModStorage.writer(name)` is hooked (`rbs.StorageHook`, `rbs.ModFiles`): only names the mod asks for as
  `rbs_built/<one of our mods>/media/models_X/....x` (or `.fbx`), and only from our own mods' storage, are written into
  that mod's folder. Every other file of every mod goes where the game puts it.
- `RBSHook` uses only public game methods through reflection. For a zombie it asks the script manager for
  `RBS_Zombie{Female,Male}_{Thin,Normal,Fat,Obese}` – model scripts and meshes from the *Real Body Shape - Zombie Bodies*
  mod – and otherwise calls the original method. Any failure falls back to the original behaviour.
- The folder stores SHA-256 hashes of the game classes it was built from; both `status.bat` and the hook at runtime
  compare them with the installed game and warn when they differ.
- **Missing limbs (v5):** `AnimationPlayer.getSkinTransforms(SkinningData)` returns the per-bone matrix palette
  that skins a mesh. For a zombie flagged by the *Zombie Dismemberment* mod, `rbs.Limbs` overwrites the matrices of
  the hidden bones (hand + fingers, forearm, upper arm, thigh + calf + foot) with a matrix that moves every vertex
  onto the joint the limb hangs from: those triangles become zero-area (invisible) and the few blended vertices at
  the joint pinch into a stump. The same palette skins every 3D clothing piece, so sleeves, gloves, trousers and
  shoes vanish with the limb - no extra meshes needed. `AnimatedModel.getAnimationPlayer()` is hooked only to learn
  which visual `DeadBodyAtlas` is drawing, so corpses get the same treatment. The mod's Lua and the hook compute the
  same seed from the zombie's looks (skin, body hair, hair, beard, hair colour - never the outfit, which corpses do
  not keep in the save), so blood, crawling and the hidden bones always agree, also after reloading.
- **Zombie clothes (v5):** the main mod reshapes *your* 3D clothes by rewriting their model files, and every
  character wearing the same piece loads the same file, so zombies of your sex used to wear your shape (and a fat
  zombie's clothes were then pushed out a second time). The *Zombie Bodies* mod ships untouched copies of those
  files under `media/models_X/RBSClean/`; `ModelManager.newAdditionalModelInstance(...)` is hooked so a zombie's
  clothing model loads the copy instead (`rbs.Clean`; only when the copy is the same file type the game would load).
  Corpses build their clothes in `AnimatedModel.addClothingItem(...)` without a character, so that method is hooked
  too, to tell `Clean` the clothes belong to a zombie. On top of the copies, `rbs.Fit` multiplies a per-bone
  bind-space map (Normal body -> the zombie's variant) into the skin matrices of every non-body mesh, so the
  clothes follow thin / fat / obese bodies.
- **Other mods' clothes on the player (v6.7):** `rbs.PlayerFit` does for the player what `Fit` does for zombies,
  from tables fitted offline per shape parameter (`PlayerFitTable`: fat, thin, belly, chest, arms, legs, bust, hips,
  waist), mixed with the shape the mod last built the body for (`RealBodyShape_built.txt`). A piece is recognised
  by its model path (`ModelMesh.getPath()`); the mod lists the models it has data for in `RealBodyShape_fit.txt`
  (written at every game start; an older file means the mod is off and nothing is done), and those, hair, beards
  and bags carried in the hand are left alone.
- **Heights (v6):** `rbs.Height` works on the model-space bone matrices right after
  `AnimationPlayer.UpdateSkinTransforms()` (and `transformRootChildBones`, which rebuilds them on a turn-around).
  Not a scale of the whole model: the legs, trunk, neck and arms get longer or shorter, the head, hands and feet keep
  their size, and the body moves so the feet stay on the ground. Only joint positions change, so clothes, held
  items, corpses and the game's hit points follow, and nothing builds up from frame to frame.
- **Head look (v6):** `rbs.HeadLook` turns the neck (35 %) and head (65 %) in model space at the same point, smoothed
  and speed-limited. It picks the nearest zombie the player is shown on screen; it never changes what the game
  thinks the character sees. Standing still, the target is the camera of the isometric view (south-east, 30 degrees
  up).
- **Soft body physics (v6):** `rbs.Jiggle` runs a small spring per character (belly, bust, buttocks, bag, breathing,
  hit shake) and writes the offsets into the two last slots of the matrix palette (58 and 59, unused by the game's
  skeletons). The body and clothes are drawn with the shader `RBSJiggle` that Real Body Shape 0.3.4+ ships (the
  game's `basicEffect` plus those offsets), which moves each vertex by its bind-pose position, so the body and every
  clothing piece on it move together. Since v6.5, pieces that are stiff or hang on the body (the `BackPacks` model
  folder, canteens, chest rigs, skinned armour) get `RBSJiggleBag` instead, the same shader with `RBS_BAG` defined
  (Real Body Shape 0.3.6+): only the belly, breathing and their own sway, so the bust, buttocks and thighs move under
  them. Torso armour and chest rigs also hold the player's bust and belly (25 %). Without that shader they move as before.
- **Face layer (prepared, v6):** `SmartTexture.calculate()` and `ModelInstanceTextureCreator.init(...)` are hooked so a
  later version of the mod can add a finer face layer to player skins. Without the layer files nothing happens.
- **ZombieBuddy build:** the same runtime classes, renamed to the package `rbszb` and loaded by ZombieBuddy with
  Byte Buddy advice on the same methods (`zb/`). The classpath copy checks whether that build is running and then
  only passes calls through, so the two never apply twice.

## 9. FAQ

**ZombieBuddy?** Use the ZombieBuddy mod of the Workshop item instead of this download (see the top of this page).
Both together are fine: the ZombieBuddy one is used.

**Multiplayer?** The patch is client-side: it only changes what your own game draws. Since v6.7 (mod 0.3.8+, with
*Zombie Bodies* on) the other players get the body variant nearest their weight, which their game sends through the
server whenever it changes by 1 kg; until it arrives they have the normal body. They get one of four bodies, not
their exact shape (their muscles and style are not shown). `RealBodyShape.ZOMBIES.players = false` switches it off.
The head look is shown for your own character only, and the server still thinks every zombie has the normal body.

**Linux / macOS?** The launcher scripts differ (`projectzomboid.sh`). The Java part would work; the installer is
Windows-only for now.

**A mod that replaces the body?** The zombie variants are made from the vanilla body, so zombies get
vanilla-shaped bodies.

**Is this safe / allowed?** It is an unofficial modification of how the game is launched, fully reversible, with no
game code redistributed and no advantage in multiplayer. It is not endorsed by The Indie Stone. Use at your own risk.

## 10. Build from source

Requires a JDK 11 or newer (the bundled game runtime has no compiler).
```
build.bat            -> dist\rbs_agent.jar  and  RealBodyShapeZombiesPatch-vN.zip
```
Sources: `src/rbs/` – `ClassPatcher` (class-file rewriter), `RBSAgent` (patch specs, also usable as `-javaagent`
with a plain `java.exe`), `RBSHook` (runtime logic), `Limbs` (missing limbs, v5), `Fit` / `FitTable` / `Clean`
(zombie clothes, v5), `Height`, `HeadLook`, `Jiggle`, `FaceLayer` (v6), `MakePatch` (installer), `Marker`,
`PatchUpdate` (remakes the patch folder), `StorageHook` / `ModFiles` (game 42.23), `PatchTest` / `CpCheck` / `VerifyLoader` (offline checks). `zb/` – the ZombieBuddy patches (`rbszb/Patches.java`)
and their offline check; that jar is built against the game and ZombieBuddy jars and ships in the Workshop item.
The GitHub Actions workflow builds the same zip on every push so the released jar can be reproduced from source.

## 11. License

MIT – see `LICENSE`. Project Zomboid is a trademark of The Indie Stone; this project is not affiliated with them.

---

# (TH) คู่มือภาษาไทย

> **เกมเปลี่ยนเวอร์ชัน (เช่น 42.22 เป็น 42.23)?** ต้องลงแพตช์ใหม่: โหลดตัวล่าสุดจากหน้า **Releases** แล้วรัน `install.bat` เพราะแพตช์สร้างจากไฟล์เกมในเครื่องคุณ
> ส่วน mod อัปเดตไม่ต้องโหลดใหม่ ถ้าเกมปิดเองตอนเปิดหลังเกมอัปเดต สาเหตุคือข้อนี้ คนที่ใช้ ZombieBuddy ไม่ต้องทำอะไร
>
> ตั้งแต่เกม 42.23 ตัวละครจะอ้วน/ผอมได้ต้องมีแพตช์นี้ (v6.17 ขึ้นไป, mod 0.4.9 ขึ้นไป) หรือใช้ผ่าน ZombieBuddy

## มันทำอะไร
ปกติเกมใช้โมเดลร่างกาย "ตัวเดียว" ร่วมกันทั้งผู้เล่นและซอมบี้ทุกตัว mod Real Body Shape จึงทำให้ซอมบี้อ้วน/ผอมตามผู้เล่น
แพตช์นี้แก้จุดนั้น: ซอมบี้แต่ละตัว (และศพของมัน) ได้ร่างของตัวเอง ผอม / ปกติ / อ้วน / อ้วนมาก และส่วนสูงของตัวเอง คงที่ต่อตัว ส่วนผู้เล่นยังเปลี่ยนตามน้ำหนักจริงเหมือนเดิม
- v6: ตัวละครหันหัวมองซอมบี้ที่มองเห็น ซอมบี้ที่ไล่เราหันมามอง ยืนนิ่งครบ 2 นาทีตัวละครเงยหน้ามองกล้อง (แค่ภาพ ไม่เปลี่ยนการมองเห็นในเกม)
- v6: ส่วนนิ่มกระเพื่อม ท้อง หน้าอก ก้น กระเป๋าหลัง การหายใจ การสั่นตอนโดนตี และกระโปรงคลุมตักตอนนั่ง
- v6.5: กระเป๋า เป้ กระติกน้ำ chest rig และเกราะ ไม่เด้งตามเนื้อแล้ว (แกว่งของมันเอง) เกราะลำตัวกับ chest rig รัดอกและพุงให้เด้งน้อยลง (ต้องใช้ mod 0.3.6 ขึ้นไป)
- v6.6: ใช้กับเกม 42.22.2 ได้ (เกมรุ่นนี้เซ็นไฟล์ jar รุ่นเก่าของ patch ทำให้เกมปิดตอนเริ่ม), ใส่แค่ชุดชั้นใน หน้าอกกับก้นเด้งน้อยลง และแจ็กเก็ตกับเสื้อโค้ตของ mod เสื้อผ้าบางตัวนับเป็นเสื้อผ้าแล้ว
- v6.7: ตอนถืออาวุธแล้วหัวหันไปหาซอมบี้ มือไม่หลุดจากอาวุธแล้ว (เดิมแขนหมุนตามคอ ขวานเหมือนลอยออกจากมือ)
- v6.7: เสื้อผ้า 3D ที่ mod ไม่มีข้อมูล (ส่วนใหญ่มาจาก mod เสื้อผ้าอื่น) อ้วน/ผอมตามตัวละครแบบคร่าวๆ (ต้องใช้ mod 0.3.8 ขึ้นไป และเปิด mod เสริม Real Body Shape - Other Mods' Clothes)
- v6.7: เล่นหลายคน ผู้เล่นคนอื่นได้ร่างที่ใกล้น้ำหนักของเขาที่สุด (ผอม / ปกติ / อ้วน / อ้วนมาก แบบเดียวกับซอมบี้) เสื้อผ้าและการเด้งตามร่างนั้น น้ำหนักส่งผ่าน server (เดิมคนเพศเดียวกับเราได้หุ่นของเรา; ต้องใช้ mod 0.3.8 ขึ้นไป และเปิด Zombie Bodies)
- v5: ซ่อนแขน/ขาที่ขาดให้ mod ตัวเลือก Zombie Dismemberment

**ใช้ ZombieBuddy อยู่แล้ว?** ไม่ต้องโหลดตัวนี้ ใน Workshop item มี **Real Body Shape - zombie patch through ZombieBuddy** เปิดใน mod list ได้เลย ถ้าลงทั้งสองแบบ จะใช้ตัว ZombieBuddy

## ต้องมีอะไร
- Windows + Project Zomboid Build 42 (Steam)
- Workshop item **Real Body Shape 0.3.4** ขึ้นไป (เกม 42.23 ต้องใช้ 0.4.9 ขึ้นไป) เปิด Real Body Shape กับ **Real Body Shape - Zombie Bodies**
  และ **Real Body Shape - Zombie Dismemberment** ถ้าต้องการแขน/ขาขาด
- **ไม่ต้องลง Java** ใช้ Java ที่มากับเกม (`jre64`)

## ติดตั้ง
1. ดาวน์โหลด zip จากหน้า Releases แตกไว้ที่ไหนก็ได้
2. **ปิดเกม**
3. ดับเบิลคลิก `install.bat` → หน้าต่างดำจะพิมพ์ `patched` กับ `verified` หลายบรรทัด, `written`, `in place`, `launcher`, `DONE`
   ถ้าขึ้น `Project Zomboid folder not found` ให้เปิด cmd แล้วรัน `install.bat "D:\...\steamapps\common\ProjectZomboid"`
   อัปเดตจากเวอร์ชันเก่า: รัน `install.bat` ตัวใหม่ได้เลย มันแทนของเดิมให้
4. เปิดเกม → Mods → เปิดทั้ง Real Body Shape และ Real Body Shape - Zombie Bodies (จะเปิด Zombie Dismemberment ด้วยก็ได้) → โหลดเซฟ
5. เช็คใน `%USERPROFILE%\Zomboid\console.txt` ต้องมี `[RBS hook] ready (classpath) v6.7 ...` และ `[RealBodyShape] zombie bodies: patch active`

สิ่งที่ถูกแก้ในเครื่อง: สร้างโฟลเดอร์ `%USERPROFILE%\Zomboid\RealBodyShape\patch` (สร้างจาก `projectzomboid.jar` ของคุณเอง)
และเติม 2 รายการหน้า `"classpath"` ใน `ProjectZomboid64.json` ของเกม (สำรองไฟล์เดิมเป็น `.rbs_backup`) ไม่แตะไฟล์อื่นของเกมเลย

## ตั้งค่า
ทุกค่าอยู่ใน `RealBodyShape.lua` ของ mod: `RealBodyShape.ZOMBIES` (สัดส่วนซอมบี้ ผอม 15 / ปกติ 55 / อ้วน 22 / อ้วนมาก 8),
`RealBodyShape.HEIGHT` (ส่วนสูง ±15%), `RealBodyShape.JIGGLE` (การกระเพื่อม เป็น %), `RealBodyShape.LOOK` (การหันหัว; `idle` = ยืนนิ่งกี่วินาทีแล้วมองกล้อง, 0 = ปิด)
(`enabled = false` = ปิดส่วนนั้นโดยไม่ต้องถอดแพตช์) ค่าใหม่มีผลภายในไม่กี่วินาทีหลังโหลดเซฟ ไม่ต้องเปิดเกมใหม่

## ซอมบี้แขน/ขาขาด (ตัวเลือก, แพตช์ v5 ขึ้นไป)
เปิด mod ตัวที่ 3 ใน item: **Real Body Shape - Zombie Dismemberment** ซอมบี้ส่วนน้อย (รวมราว 6.5%) จะมือขาด / ขาดจากข้อศอก / แขนขาดทั้งท่อน /
ขาขาดข้างเดียวหรือสองข้าง (พวกขาขาดจะคลานและไม่ลุกอีก) มีเลือดที่ตอ ศพคงสภาพเดิม ตัวไหนขาดอะไรคำนวณจากหน้าตาของมัน จึงเป็นตัวเดิมทุกครั้ง
สัดส่วนแก้ได้ที่ `RealBodyShape.LIMBS` ใน `RealBodyShapeLimbs.lua` (`enabled = false` = ปิด) ถ้าไม่มีแพตช์จะเห็นแค่เลือดกับการคลาน แขนขายังอยู่

## เกมอัปเดต
พอเกมเปลี่ยนเวอร์ชัน ให้ **โหลดตัวล่าสุดจากหน้า Releases ปิดเกม แล้วรัน `install.bat`** อย่าใช้ไฟล์เก่าที่เก็บไว้ (ตัวเก่าอาจทิ้งไฟล์ของเกมเวอร์ชันก่อนไว้)
ถ้าเกมปิดเองตอนเปิด ไม่มีอะไรพัง ลงใหม่ก็หาย หรือลบโฟลเดอร์ `Zomboid\RealBodyShape` เพื่อเล่นแบบไม่มีแพตช์ไปก่อน
ส่วน mod Real Body Shape อัปเดตบน Workshop ไม่ต้องโหลดใหม่
`status.bat` ใช้ดูว่าแพตช์ยังตรงกับเกมหรือไม่

## ถอด
ปิดเกม → `uninstall.bat` (หรือเอาไฟล์ `.rbs_backup` มาแทน json) เกมกลับเป็นปกติ
ถ้าเคยใช้ `uninstall.bat` ของ v5 แล้วขึ้น `nothing to change` (installer ของ ZombieBuddy เขียน json ใหม่เป็นบรรทัดเดียว) ให้ใช้ตัวของ v6

## ปัญหาที่พบบ่อย
- เกมปิดทันทีตอนเริ่ม และ `console.txt` มีคำว่า signer information → patch เก่ากว่า v6.6 ใช้กับเกม 42.22.2 ไม่ได้ ให้รัน `install.bat` จาก v6.6 หรือลบโฟลเดอร์ `Zomboid\RealBodyShape` ในโฟลเดอร์ผู้ใช้เพื่อเล่นแบบไม่มี patch
- เกมเปิดไม่ขึ้นหลังติดตั้ง → `uninstall.bat` แล้วส่ง `console.txt` มาแจ้ง
- `jiggle: shader RBSJiggle not found` → mod Real Body Shape เก่ากว่า 0.3.4 ให้อัปเดต
- `WARNING model script RBS_Zombie... not found` → ยังไม่ได้เปิด mod Real Body Shape - Zombie Bodies
- ไม่มีบรรทัด `[RBS hook]` เลย → เกมเปิดก่อน install เสร็จ หรือเกมเพิ่งอัปเดต → รัน `status.bat` แล้ว `install.bat`
- ซอมบี้โครงกระดูกไม่เปลี่ยน → ตั้งใจ มันใช้โมเดลของตัวเองอยู่แล้ว

## ข้อควรรู้
แพตช์นี้ไม่เป็นทางการ แก้วิธีเปิดเกม (ไม่แก้ไฟล์เกม) ถอดได้ทั้งหมด ไม่แจกโค้ดของเกม เปลี่ยนแค่ภาพในเครื่องตัวเอง (เล่นหลายคน: ใครอยากเห็นร่างของคนอื่นต้องลงในเครื่องตัวเอง) ใช้ด้วยความเสี่ยงของตัวเอง
