package org.dynmap.hdmap;

import static org.dynmap.JSONUtils.s;

import org.dynmap.DynmapWorld;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.dynmap.Client;
import org.dynmap.Color;
import org.dynmap.ConfigurationNode;
import org.dynmap.DynmapChunk;
import org.dynmap.DynmapCore;
import org.dynmap.DynmapCore.CompassMode;
import org.dynmap.Log;
import org.dynmap.MapManager;
import org.dynmap.MapTile;
import org.dynmap.MapType;
import org.dynmap.MapType.ImageFormat;
import org.dynmap.MapTypeState;
import org.dynmap.markers.impl.MarkerAPIImpl;
import org.dynmap.renderer.CustomRendererData;
import org.dynmap.renderer.RenderPatch;
import org.dynmap.renderer.RenderPatchFactory.SideVisible;
import org.dynmap.storage.MapStorage;
import org.dynmap.storage.MapStorageTile;
import org.dynmap.utils.BlockStep;
import org.dynmap.hdmap.HDBlockModels.CustomBlockModel;
import org.dynmap.hdmap.TexturePack.BlockTransparency;
import org.dynmap.hdmap.TexturePack.HDTextureMap;
import org.dynmap.utils.DynmapBufferedImage;
import org.dynmap.utils.LightLevels;
import org.dynmap.utils.DynLongHashMap;
import org.dynmap.utils.MapChunkCache;
import org.dynmap.utils.MapIterator;
import org.dynmap.utils.Matrix3D;
import org.dynmap.utils.PatchDefinition;
import org.dynmap.utils.Polygon;
import org.dynmap.utils.TileFlags;
import org.dynmap.utils.Vector3D;
import org.json.simple.JSONObject;

public class IsoHDPerspective implements HDPerspective {
    private final String name;
    private final int hashcode;
    /* View angles */
    public final double azimuth;  /* Angle in degrees from looking north (0), east (90), south (180), or west (270) */
    public final double compassazimuth;	// Angle in degrees from looking north (0), east (90), for the compass (default same as azimuth)
    public final double inclination;  /* Angle in degrees from horizontal (0) to vertical (90) */
    public final int maxheight;
    public final int minheight;
    /* Coordinate space for tiles consists of a plane (X, Y), corresponding to the projection of each tile on to the
     * plane of the bottom of the world (X positive to the right, Y positive to the top), with Z+ corresponding to the
     * height above this plane on a vector towards the viewer).  Logically, this makes the parallelogram representing the
     * space contributing to the tile have consistent tile-space X,Y coordinate pairs for both the top and bottom faces
     * Note that this is a classic right-hand coordinate system, while minecraft's world coordinates are left handed 
     * (X+ is south, Y+ is up, Z+ is east). 
     */
    /* Transformation matrix for taking coordinate in world-space (x, y, z) and finding coordinate in tile space (x, y, z) */
    private final Matrix3D world_to_map;
    private final Matrix3D map_to_world;
    
    /* Scale for default tiles */
    private final int basemodscale;
    
    /* dimensions of a map tile */
    public static final int tileWidth = 128;
    public static final int tileHeight = 128;

    /* Maximum and minimum inclinations */
    public static final double MAX_INCLINATION = 90.0;
    public static final double MIN_INCLINATION = 20.0;
    
    /* Maximum and minimum scale */
    public static final int MAX_SCALE = 64;
    public static final int MIN_SCALE = 1;
    
    private boolean need_biomedata = false;
    private boolean need_rawbiomedata = false;

    /*
     * Rays start slightly off the pixel center. A ray through the exact center can follow the edges of a model and miss it,
     * which hides fence posts on flat maps with 4 pixels per block. The axes differ to stay off diagonal edges as well.
     */
    private static final double PIXEL_CENTER_X = 0.5 + 1.0 / 1024;
    private static final double PIXEL_CENTER_Y = 0.5 + 1.0 / 2048;

    private static final BlockStep [] semi_steps = { BlockStep.Y_PLUS, BlockStep.X_MINUS, BlockStep.X_PLUS, BlockStep.Z_MINUS, BlockStep.Z_PLUS };

    class OurPerspectiveState implements HDPerspectiveState {
        int ignoreUntil = -1;
        int blocktypeid = 0;
        int blockdata = 0;
        int blockrenderdata = -1;
        final Vector3D top = new Vector3D(), bottom = new Vector3D(), direction = new Vector3D();
        int px, py;
        BlockStep laststep = BlockStep.Y_MINUS;
        
        BlockStep stepx, stepy, stepz;

        /* Scaled models for non-cube blocks */
        private final HDBlockModels.HDScaledBlockModels scalemodels;
        private final int modscale;

        /* Section-level raytrace variables */
        int sx, sy, sz;
        double sdt_dx, sdt_dy, sdt_dz;
        double st_next_x, st_next_y, st_next_z;
        /* Raytrace state variables */
        double dx, dy, dz;
        int x, y, z;
        double dt_dx, dt_dy, dt_dz, t;
        int n;
        int x_inc, y_inc, z_inc;        
        double t_next_y, t_next_x, t_next_z;
        boolean nonairhit;
        /* Subblock tracer state */
        int mx, my, mz;
        double xx, yy, zz;
        double mdt_dx;
        double mdt_dy;
        double mdt_dz;
        double togo;
        double mt_next_x, mt_next_y, mt_next_z;
        int subalpha;
        double mt;
        double mtend;
        int mxout, myout, mzout;
        /* Patch state and work variables */
        Vector3D v0 = new Vector3D();
        Vector3D vS = new Vector3D();
        Vector3D d_cross_uv = new Vector3D();
        double patch_t[] = new double[HDBlockModels.getMaxPatchCount()];
        double patch_u[] = new double[HDBlockModels.getMaxPatchCount()];
        double patch_v[] = new double[HDBlockModels.getMaxPatchCount()];
        BlockStep patch_step[] = new BlockStep[HDBlockModels.getMaxPatchCount()];
        int patch_id[] = new int[HDBlockModels.getMaxPatchCount()];
        PatchDefinition patch_def[] = new PatchDefinition[HDBlockModels.getMaxPatchCount()];
        PatchSpill.Owner[] patch_owner = new PatchSpill.Owner[patch_t.length];
        PatchDefinition cur_patch_def;
        final Vector3D patch_normal = new Vector3D();
        int cur_patch = -1;
        double cur_patch_u;
        double cur_patch_v;
        double cur_patch_t;
        
        int[] subblock_xyz = new int[3];
        final MapIterator mapiter;
        final boolean isnether;
        boolean skiptoair;
        final int worldheight;
        final int heightmask;
        final LightLevels llcache[];
        
        /* Cache for custom model patch lists */
        private final DynLongHashMap custom_meshes;
        private final DynLongHashMap custom_renderdata;

        private final PatchSpill spill;
        private final PatchSpill.Owner sharedCell = new PatchSpill.Owner(0, 0, 0, null, null);

        public OurPerspectiveState(MapIterator mi, PatchSpill spill, boolean isnether, int scaled) {
            mapiter = mi;
            this.spill = spill;
            this.isnether = isnether;
            worldheight = mapiter.getWorldHeight();
            int shift;
            for(shift = 0; (1<<shift) < worldheight; shift++) {}
            heightmask = (1<<shift) - 1;
            llcache = new LightLevels[4];
            for(int i = 0; i < llcache.length; i++)
                llcache[i] = new LightLevels();
            custom_meshes = new DynLongHashMap();
            custom_renderdata = new DynLongHashMap();
            modscale = basemodscale << scaled;
            scalemodels = HDBlockModels.getModelsForScale(basemodscale << scaled);
        }
        
        private final void updateSemitransparentLight(LightLevels ll, boolean subtract) {
        	int emitted = 0, sky = 0;

            if(subtract) {
                for (int i = 0; i < semi_steps.length; i++) {
                    BlockStep s = semi_steps[i];
                    mapiter.stepPosition(s);
                    int v = mapiter.getBlockEmittedLight();
                    if (v - 1 > emitted) emitted = v - 1;
                    v = mapiter.getBlockSkyLight();
                    if (s != BlockStep.Y_PLUS && v > 0)
                        v -= 1;
                    if (v > sky) sky = v;
                    mapiter.unstepPosition(s);
                }
            }
            else {
                for(int i = 0; i < semi_steps.length; i++) {
                    BlockStep s = semi_steps[i];
                    mapiter.stepPosition(s);
                    int v = mapiter.getBlockEmittedLight();
                    if(v > emitted) emitted = v;
                    v = mapiter.getBlockSkyLight();
                    if(v > sky) sky = v;
                    mapiter.unstepPosition(s);
                }
            }
        	ll.sky = sky;
        	ll.emitted = emitted;
        }
        /**
         * Update sky and emitted light 
         */
        private void updateLightLevel(LightLevels ll) {
            switch (HDTextureMap.getTransparency(mapiter.getBlockTypeID(), mapiter.getBlockData())) {
                case OPAQUE:
                    mapiter.unstepPosition(laststep);  /* Back up to block we entered on */
                    if (mapiter.getY() >= worldheight) {
                        ll.sky = 15;
                        ll.emitted = 0;
                    } else if (HDTextureMap.getTransparency(mapiter.getBlockTypeID(), mapiter.getBlockData())
                            == BlockTransparency.SEMITRANSPARENT) {
                        updateSemitransparentLight(ll, true);
                    } else {
                        ll.sky = mapiter.getBlockSkyLight();
                        ll.emitted = mapiter.getBlockEmittedLight();
                    }
                    mapiter.stepPosition(laststep);
                    break;
                case SEMITRANSPARENT:
                    updateSemitransparentLight(ll, false);
                    break;
                default:
                    ll.sky = mapiter.getBlockSkyLight();
                    ll.emitted = mapiter.getBlockEmittedLight();
                    break;
            }
        }
        /**
         * Get light level - only available if shader requested it
         */
        public final void getLightLevels(LightLevels ll) {
            updateLightLevel(ll);
        }
        /**
         * Get sky light level - only available if shader requested it
         */
        public final void getLightLevelsAtStep(BlockStep step, LightLevels ll) {
            if(((step == BlockStep.Y_MINUS) && (y == 0)) ||
                    ((step == BlockStep.Y_PLUS) && (y == worldheight))) {
                getLightLevels(ll);
                return;
            }

            if(laststep == BlockStep.Y_MINUS && (y == worldheight)){
                getLightLevels(ll);
                return;
            }

            mapiter.stepPosition(step);
            updateLightLevel(ll);
            mapiter.unstepPosition(step);
        }

        public final void getLightLevelsAt2Step(BlockStep step0, BlockStep step1, LightLevels ll) {
            if(((step0 == BlockStep.Y_MINUS) && (y == 0)) ||
                    ((step0 == BlockStep.Y_PLUS) && (y == worldheight))) {
                getLightLevels(ll);
                return;
            }
            if(((step1 == BlockStep.Y_MINUS) && (y == 0)) ||
                    ((step1 == BlockStep.Y_PLUS) && (y == worldheight))) {
                getLightLevels(ll);
                return;
            }
            if(laststep == BlockStep.Y_MINUS && (y == worldheight)){
                getLightLevels(ll);
                return;
            }

            mapiter.stepPosition(step0);
            mapiter.stepPosition(step1);
            updateLightLevel(ll);
            mapiter.unstepPosition(step1);
            mapiter.unstepPosition(step0);
        }
        /**
         * Get current block type ID
         */
        public final int getBlockTypeID() { return blocktypeid; }
        /**
         * Get current block data
         */
        public final int getBlockData() { return blockdata; }
        /**
         * Get current block render data
         */
        public final int getBlockRenderData() { return blockrenderdata; }
        /**
         * Get direction of last block step
         */
        public final BlockStep getLastBlockStep() { return laststep; }
        /**
         * Get perspective scale
         */
        public final double getScale() { return modscale; }
        /**
         * Get start of current ray, in world coordinates
         */
        public final Vector3D getRayStart() { return top; }
        /**
         * Get end of current ray, in world coordinates
         */
        public final Vector3D getRayEnd() { return bottom; }
        /**
         * Get pixel X coordinate
         */
        public final int getPixelX() { return px; }
        /**
         * Get pixel Y coordinate
         */
        public final int getPixelY() { return py; }
        /**
         * Get map iterator
         */
        public final MapIterator getMapIterator() { return mapiter; }
        /**
         * Return submodel alpha value (-1 if no submodel rendered)
         */
        public int getSubmodelAlpha() {
            return subalpha;
        }
        /** Aim the ray through the pixel at the given map coordinates, from one world height to another. */
        void aim(double pixelX, double pixelY, double topY, double bottomY) {
            top.x = bottom.x = pixelX + PIXEL_CENTER_X;
            top.y = bottom.y = pixelY + PIXEL_CENTER_Y;
            top.z = topY;
            bottom.z = bottomY;
            map_to_world.transform(top);
            map_to_world.transform(bottom);
            direction.set(bottom);
            direction.subtract(top);
        }
        /**
         * Initialize raytrace state variables
         */
        private void raytrace_init() {
            /* Compute total delta on each axis */
            dx = Math.abs(direction.x);
            dy = Math.abs(direction.y);
            dz = Math.abs(direction.z);
            /* Compute parametric step (dt) per step on each axis */
            dt_dx = 1.0 / dx;
            dt_dy = 1.0 / dy;
            dt_dz = 1.0 / dz;
            /* Initialize parametric value to 0 (and we're stepping towards 1) */
            t = 0;
            /* Compute number of steps and increments for each */
            n = 1;

            /* Initial section coord */
            sx = fastFloor(top.x/16.0);
            sy = fastFloor(top.y/16.0);
            sz = fastFloor(top.z/16.0);
            /* Compute parametric step (dt) per step on each axis */
            sdt_dx = 16.0 / dx;
            sdt_dy = 16.0 / dy;
            sdt_dz = 16.0 / dz;
            
            /* If perpendicular to X axis */
            if (dx == 0) {
                x_inc = 0;
                st_next_x = Double.MAX_VALUE;
                stepx = BlockStep.X_PLUS;
                mxout = modscale;
            }
            /* If bottom is right of top */
            else if (bottom.x > top.x) {
                x_inc = 1;
                n += fastFloor(bottom.x) - x;
                st_next_x = (fastFloor(top.x/16.0) + 1 - (top.x/16.0)) * sdt_dx;
                stepx = BlockStep.X_PLUS;
                mxout = modscale;
            }
            /* Top is right of bottom */
            else {
                x_inc = -1;
                n += x - fastFloor(bottom.x);
                st_next_x = ((top.x/16.0) - fastFloor(top.x/16.0)) * sdt_dx;
                stepx = BlockStep.X_MINUS;
                mxout = -1;
            }
            /* If perpendicular to Y axis */
            if (dy == 0) {
                y_inc = 0;
                st_next_y = Double.MAX_VALUE;
                stepy = BlockStep.Y_PLUS;
                myout = modscale;
            }
            /* If bottom is above top */
            else if (bottom.y > top.y) {
                y_inc = 1;
                n += fastFloor(bottom.y) - y;
                st_next_y = (fastFloor(top.y/16.0) + 1 - (top.y/16.0)) * sdt_dy;
                stepy = BlockStep.Y_PLUS;
                myout = modscale;
            }
            /* If top is above bottom */
            else {
                y_inc = -1;
                n += y - fastFloor(bottom.y);
                st_next_y = ((top.y/16.0) - fastFloor(top.y/16.0)) * sdt_dy;
                stepy = BlockStep.Y_MINUS;
                myout = -1;
            }
            /* If perpendicular to Z axis */
            if (dz == 0) {
                z_inc = 0;
                st_next_z = Double.MAX_VALUE;
                stepz = BlockStep.Z_PLUS;
                mzout = modscale;
            }
            /* If bottom right of top */
            else if (bottom.z > top.z) {
                z_inc = 1;
                n += fastFloor(bottom.z) - z;
                st_next_z = (fastFloor(top.z/16.0) + 1 - (top.z/16.0)) * sdt_dz;
                stepz = BlockStep.Z_PLUS;
                mzout = modscale;
            }
            /* If bottom left of top */
            else {
                z_inc = -1;
                n += z - fastFloor(bottom.z);
                st_next_z = ((top.z/16.0) - fastFloor(top.z/16.0)) * sdt_dz;
                stepz = BlockStep.Z_MINUS;
                mzout = -1;
            }
            /* Walk through scene */
            laststep = BlockStep.Y_MINUS; /* Last step is down into map */
            nonairhit = false;
            skiptoair = isnether;
        }

        private final boolean handleSubModel(short[] model, HDShaderState[] shaderstate, boolean[] shaderdone) {
            boolean firststep = true;
            
            while(!raytraceSubblock(model, firststep)) {
                if (shade(shaderstate, shaderdone)) return true;
                firststep = false;
            }
            return false;
        }
        
        boolean handlePatches(RenderPatch[] patches, HDShaderState[] shaderstate, boolean[] shaderdone) {
            int count = collectHits(patches, 0, null);
            return count > 0 && shadeHits(count, null, shaderstate, shaderdone);
        }

        /** Add the hits of a block after the first hitcnt ones. With an owner, keep only the hits inside the shared cell. */
        private int collectHits(RenderPatch[] patches, int hitcnt, PatchSpill.Owner owner) {
            growHits(hitcnt + patches.length);
            int blockX = owner == null ? x : owner.x;
            int blockY = owner == null ? y : owner.y;
            int blockZ = owner == null ? z : owner.z;
            /* Loop through patches : compute intercept values for each */
            for(int i = 0; i < patches.length; i++) {
                PatchDefinition pd = (PatchDefinition)patches[i];
                /* Compute origin of patch */
                v0.x = blockX + pd.x0;
                v0.y = blockY + pd.y0;
                v0.z = blockZ + pd.z0;
                /* Compute cross product of direction and V vector */
                d_cross_uv.set(direction);
                d_cross_uv.crossProduct(pd.v);
                /* Compute determinant - inner product of this with U */
                double det = pd.u.innerProduct(d_cross_uv);
                /* If parallel to surface, no intercept */
                switch(pd.sidevis) {
                    case TOP:
                        if (det < 0.000001) {
                            continue;
                        }
                        break;
                    case BOTTOM:
                        if (det > -0.000001) {
                            continue;
                        }
                        break;
                    case BOTH:
                    case FLIP:
                        if((det > -0.000001) && (det < 0.000001)) {
                            continue;
                        }
                        break;
                }
                double inv_det = 1.0 / det; /* Calculate inverse determinant */
                /* Compute distance from patch to ray origin */
                vS.set(top);
                vS.subtract(v0);
                /* Compute u - slope times inner product of offset and cross product */
                double u = inv_det * vS.innerProduct(d_cross_uv);
                if((u <= pd.umin) || (u >= pd.umax)) {
                    continue;
                }
                /* Compute cross product of offset and U */
                vS.crossProduct(pd.u);
                /* Compute V using slope times inner product of direction and cross product */
                double v = inv_det * direction.innerProduct(vS);
                if((v <= pd.vmin) || (v >= pd.vmax) || ((u + v) >= pd.uplusvmax)) {
                    continue;
                }
                /* Compute parametric value of intercept */
                double t = inv_det * pd.v.innerProduct(vS);
                if (t > 0.000001 && (owner == null || isInSharedCell(owner, t))) { /* We've got a hit */

                    double actualU = u;
                    double actualV = v;

                    if(pd.explicitTexCoords != null){
                        actualU = u * pd.explicitTexCoords[2] + v*pd.explicitTexCoords[4] + (1-u-v) * pd.explicitTexCoords[0];
                        actualV = u * pd.explicitTexCoords[3] + v*pd.explicitTexCoords[5] + (1-u-v) * pd.explicitTexCoords[1];

                        if(actualU > 1)
                            actualU -= 1.0;
                        else if(actualU < 0)
                            actualU += 1.0;

                        if(actualV > 1)
                            actualV -= 1.0;
                        else if(actualV < 0)
                            actualV += 1.0;
                    }

                    patch_t[hitcnt] = t;
                    patch_u[hitcnt] = actualU;
                    patch_v[hitcnt] = actualV;
                    patch_id[hitcnt] = pd.textureindex;
                    patch_def[hitcnt] = pd;
                    if (owner != null) patch_owner[hitcnt] = owner;
                    if(det > 0) {
                        patch_step[hitcnt] = pd.step.opposite();
                    }
                    else {
                        if (pd.sidevis == SideVisible.FLIP) {
                            patch_u[hitcnt] = 1 - actualU;
                        }
                        patch_step[hitcnt] = pd.step;
                    }
                    hitcnt++;
                }
            }
            return hitcnt;
        }

        private void growHits(int size) {
            if (size <= patch_t.length) return;
            patch_t = Arrays.copyOf(patch_t, size);
            patch_u = Arrays.copyOf(patch_u, size);
            patch_v = Arrays.copyOf(patch_v, size);
            patch_step = Arrays.copyOf(patch_step, size);
            patch_id = Arrays.copyOf(patch_id, size);
            patch_def = Arrays.copyOf(patch_def, size);
            patch_owner = Arrays.copyOf(patch_owner, size);
        }

        /** Shade the collected hits from the closest one. Return true when all shaders are done. */
        private boolean shadeHits(int count, PatchSpill.Owner[] owners, HDShaderState[] shaderstate, boolean[] shaderdone) {
            for (int i = 0; i < count; i++) {
                int closest = 0;
                for (int j = 1; j < count; j++) {
                    if (patch_t[j] < patch_t[closest]) closest = j;
                }
                if (owners != null) moveTo(owners[closest]);
                BlockStep old_laststep = laststep;
                cur_patch = patch_id[closest];
                cur_patch_u = patch_u[closest];
                cur_patch_v = patch_v[closest];
                cur_patch_def = patch_def[closest];
                cur_patch_t = patch_t[closest];
                laststep = patch_step[closest];
                boolean done = shade(shaderstate, shaderdone);
                cur_patch = -1;
                cur_patch_def = null;
                laststep = old_laststep;
                if (done) return true;
                patch_t[closest] = Double.MAX_VALUE;
            }
            return false;
        }

        private boolean shade(HDShaderState[] shaderstate, boolean[] shaderdone) {
            boolean done = true;
            for (int i = 0; i < shaderstate.length; i++) {
                if (!shaderdone[i]) shaderdone[i] = shaderstate[i].processBlock(this);
                done = done && shaderdone[i];
            }
            if (!done) nonairhit = true;
            return done;
        }

        private RenderPatch[] getPatches() {
            RenderPatch[] patches = scalemodels.getPatchModel(blocktypeid, blockdata, blockrenderdata);
            if (patches != null) return patches;
            CustomBlockModel cbm = scalemodels.getCustomBlockModel(blocktypeid, blockdata);
            if (cbm == null) return null;
            patches = getCustomMesh();
            if (patches == null) {
                CustomRendererData crd = cbm.getMeshForBlock(mapiter);
                patches = crd.getCustomMesh();
                setCustomMesh(patches);
                setCustomRenderData(crd);
            }
            return patches;
        }

        private void moveTo(PatchSpill.Owner block) {
            if (x == block.x && y == block.y && z == block.z) return;
            x = block.x;
            y = block.y;
            z = block.z;
            mapiter.initialize(x, y, z);
            blocktypeid = mapiter.getBlockTypeID();
            blockdata = mapiter.getBlockData();
            blockrenderdata = HDBlockModels.getBlockRenderData(blocktypeid, mapiter);
            // A ray can hit a neighboring model before visiting its block and caching its texture mapper
            if (block != sharedCell) getPatches();
        }

        /** Visit a cell that patches of other blocks reach, or whose block has patches that leave the cell. */
        private boolean visitSharedCell(PatchSpill.Owner owners, HDShaderState[] shaderstate, boolean[] shaderdone) {
            blocktypeid = mapiter.getBlockTypeID();
            if (skiptoair) {
                if (blocktypeid != 0) return false;
                skiptoair = false;
            }
            if (ignoreUntil >= 0 && y > ignoreUntil) return false;
            blockdata = mapiter.getBlockData();
            blockrenderdata = HDBlockModels.getBlockRenderData(blocktypeid, mapiter);
            RenderPatch[] patches = getPatches();
            sharedCell.x = x;
            sharedCell.y = y;
            sharedCell.z = z;
            for (PatchSpill.Owner owner = owners; owner != null; owner = owner.next) {
                if (owner.isAt(sharedCell)) {
                    patches = owner.patches;
                    break;
                }
            }
            short[] model = patches == null ? scalemodels.getScaledModel(blocktypeid, blockdata, blockrenderdata) : null;
            // A full block is hit where the ray enters the cell, before any patch inside
            if (patches == null && model == null && (nonairhit || blocktypeid != 0)) {
                subalpha = -1;
                if (shade(shaderstate, shaderdone)) return true;
            }

            int count = patches == null ? 0 : collectHits(patches, 0, sharedCell);
            for (PatchSpill.Owner owner = owners; owner != null; owner = owner.next) {
                if (owner.isAt(sharedCell) || (ignoreUntil >= 0 && owner.y > ignoreUntil)) continue;
                count = collectHits(owner.patches, count, owner);
            }
            boolean done = shadeHits(count, patch_owner, shaderstate, shaderdone);
            moveTo(sharedCell);
            // Submodels have no single distance to compare, so they are drawn behind the patches
            return done || (model != null && (nonairhit || blocktypeid != 0) && handleSubModel(model, shaderstate, shaderdone));
        }

        private boolean isInSharedCell(PatchSpill.Owner owner, double t) {
            return PatchSpill.cell(top.x + t * direction.x - owner.x) == sharedCell.x - owner.x
                && PatchSpill.cell(top.y + t * direction.y - owner.y) == sharedCell.y - owner.y
                && PatchSpill.cell(top.z + t * direction.z - owner.z) == sharedCell.z - owner.z;
        }

        /**
         * Process visit of ray to block
         */
        private final boolean visit_block(HDShaderState[] shaderstate, boolean[] shaderdone) {
            blocktypeid = mapiter.getBlockTypeID();
            if(skiptoair) {	/* If skipping until we see air */
                if(blocktypeid == 0) {	/* If air, we're done */
                    skiptoair = false;
                }
            }
            else if(ignoreUntil >= 0 && y > ignoreUntil){

            }
            else if(nonairhit || (blocktypeid != 0)) {
                blockdata = mapiter.getBlockData();
                blockrenderdata = HDBlockModels.getBlockRenderData(blocktypeid, mapiter);

                RenderPatch[] patches = scalemodels.getPatchModel(blocktypeid,  blockdata,  blockrenderdata);
                /* If no patches, see if custom model */
                if(patches == null) {
                    CustomBlockModel cbm = scalemodels.getCustomBlockModel(blocktypeid,  blockdata);
                    if(cbm != null) {   /* If found, see if cached already */
                        patches = this.getCustomMesh();
                        if(patches == null) {
                            CustomRendererData crd = cbm.getMeshForBlock(mapiter);
                            patches = crd.getCustomMesh();
                            this.setCustomMesh(patches);
                            this.setCustomRenderData(crd);
                        }
                    }
                }
                /* Look up to see if block is modelled */
                if(patches != null) {
                    return handlePatches(patches, shaderstate, shaderdone);
                }
                short[] model = scalemodels.getScaledModel(blocktypeid, blockdata, blockrenderdata);
                if(model != null) {
                    return handleSubModel(model, shaderstate, shaderdone);
                }
                else {
                    boolean done = true;
                    subalpha = -1;
                    for(int i = 0; i < shaderstate.length; i++) {
                        if(!shaderdone[i]) {
                            shaderdone[i] = shaderstate[i].processBlock(this);
                        }
                        done = done && shaderdone[i];
                    }
                    /* If all are done, we're out */
                    if(done)
                        return true;
                    nonairhit = true;
                }
            }
            return false;
        }
        /* Skip empty : return false if exited */
        private final boolean raytraceSkipEmpty(MapChunkCache cache) {
            while(cache.isEmptySection(sx, sy, sz) && (spill == null || spill.getSection(sx, sy, sz) == null)) {
                /* If Y step is next best */
                if((st_next_y <= st_next_x) && (st_next_y <= st_next_z)) {
                    sy += y_inc;
                    t = st_next_y;
                    st_next_y += sdt_dy;
                    laststep = stepy;
                    if(sy < 0)
                        return false;
                }
                /* If X step is next best */
                else if((st_next_x <= st_next_y) && (st_next_x <= st_next_z)) {
                    sx += x_inc;
                    t = st_next_x;
                    st_next_x += sdt_dx;
                    laststep = stepx;
                }
                /* Else, Z step is next best */
                else {
                    sz += z_inc;
                    t = st_next_z;
                    st_next_z += sdt_dz;
                    laststep = stepz;
                }
            }
            return true;
        }

        /**
         * Step block iterator: false if done
         */
        private final boolean raytraceStepIterator() {
            /* If Y step is next best */
            if ((t_next_y <= t_next_x) && (t_next_y <= t_next_z)) {
                y += y_inc;
                t = t_next_y;
                t_next_y += dt_dy;
                laststep = stepy;
                mapiter.stepPosition(laststep);
                /* If outside 0-(height-1) range */
                if((y & (~heightmask)) != 0) {
                    return false;
                }
            }
            /* If X step is next best */
            else if ((t_next_x <= t_next_y) && (t_next_x <= t_next_z)) {
                x += x_inc;
                t = t_next_x;
                t_next_x += dt_dx;
                laststep = stepx;
                mapiter.stepPosition(laststep);
            }
            /* Else, Z step is next best */
            else {
                z += z_inc;
                t = t_next_z;
                t_next_z += dt_dz;
                laststep = stepz;
                mapiter.stepPosition(laststep);
            }
            return true;
        }
        /**
         * Trace ray, based on "Voxel Tranversal along a 3D line"
         */
        void raytrace(MapChunkCache cache, HDShaderState[] shaderstate, boolean[] shaderdone) {
            /* Initialize raytrace state variables */
            raytrace_init();

            /* Skip sections until we hit a non-empty one */
            if (!raytraceSkipEmpty(cache))
                return;
            
            raytrace_section_init();
            
            if (y < 0)
                return;
            
            mapiter.initialize(x, y, z);
            if (spill != null) {
                raytraceWithSpill(shaderstate, shaderdone);
                return;
            }
            
            for (; n > 0; --n) {
                if (visit_block(shaderstate, shaderdone)) {
                    return;
                }
        		if (!raytraceStepIterator()) {
        		    return;
        		}
            }
        }

        // Keep section tracking out of the ordinary ray loop on tiles with no spilling blocks
        private void raytraceWithSpill(HDShaderState[] shaderstate, boolean[] shaderdone) {
            // Section initialization backs up slightly and can start in the preceding section
            while (n > 0) {
                int sectionX = x >> 4, sectionY = y >> 4, sectionZ = z >> 4;
                PatchSpill.Owner[] section = spill.getSection(sectionX, sectionY, sectionZ);
                do {
                    PatchSpill.Owner owners = section == null ? null : section[PatchSpill.index(x, y, z)];
                    if (owners == null ? visit_block(shaderstate, shaderdone) : visitSharedCell(owners, shaderstate, shaderdone)) return;
                    if (!raytraceStepIterator()) return;
                } while (--n > 0 && (x >> 4) == sectionX && (y >> 4) == sectionY && (z >> 4) == sectionZ);
            }
        }

        private final void raytrace_section_init() {
            t = t - 0.000001;
            double xx = top.x + t * direction.x;
            double yy = top.y + t * direction.y;
            double zz = top.z + t * direction.z;
            x = fastFloor(xx);  
            y = fastFloor(yy);  
            z = fastFloor(zz);
            t_next_x = st_next_x;
            t_next_y = st_next_y;
            t_next_z = st_next_z;
            n = 1;
            if(t_next_x != Double.MAX_VALUE) {
                if(stepx == BlockStep.X_PLUS) {
                    t_next_x = t + (x + 1 - xx) * dt_dx;
                    n += fastFloor(bottom.x) - x;
                }
                else {
                    t_next_x = t + (xx - x) * dt_dx;
                    n += x - fastFloor(bottom.x);
                }
            }
            if(t_next_y != Double.MAX_VALUE) {
                if(stepy == BlockStep.Y_PLUS) {
                    t_next_y = t + (y + 1 - yy) * dt_dy;
                    n += fastFloor(bottom.y) - y;
                }
                else {
                    t_next_y = t + (yy - y) * dt_dy;
                    n += y - fastFloor(bottom.y);
                }
            }
            if(t_next_z != Double.MAX_VALUE) {
                if(stepz == BlockStep.Z_PLUS) {
                    t_next_z = t + (z + 1 - zz) * dt_dz;
                    n += fastFloor(bottom.z) - z;
                }
                else {
                    t_next_z = t + (zz - z) * dt_dz;
                    n += z - fastFloor(bottom.z);
                }
            }
        }

        private final boolean raytraceSubblock(short[] model, boolean firsttime) {
            if(firsttime) {
            	mt = t + 0.00000001;
            	xx = top.x + mt * direction.x;  
            	yy = top.y + mt * direction.y;  
            	zz = top.z + mt * direction.z;
            	mx = (int)((xx - fastFloor(xx)) * modscale);
            	my = (int)((yy - fastFloor(yy)) * modscale);
            	mz = (int)((zz - fastFloor(zz)) * modscale);
            	mdt_dx = dt_dx / modscale;
            	mdt_dy = dt_dy / modscale;
            	mdt_dz = dt_dz / modscale;
            	mt_next_x = t_next_x;
            	mt_next_y = t_next_y;
            	mt_next_z = t_next_z;
            	if(mt_next_x != Double.MAX_VALUE) {
            		togo = ((t_next_x - t) / mdt_dx);
            		mt_next_x = mt + (togo - fastFloor(togo)) * mdt_dx;
            	}
            	if(mt_next_y != Double.MAX_VALUE) {
            		togo = ((t_next_y - t) / mdt_dy);
            		mt_next_y = mt + (togo - fastFloor(togo)) * mdt_dy;
            	}
            	if(mt_next_z != Double.MAX_VALUE) {
            		togo = ((t_next_z - t) / mdt_dz);
            		mt_next_z = mt + (togo - fastFloor(togo)) * mdt_dz;
            	}
            	mtend = Math.min(t_next_x, Math.min(t_next_y, t_next_z));
            }
            subalpha = -1;
            boolean skip = !firsttime;	/* Skip first block on continue */
            while(mt <= mtend) {
            	if(!skip) {
            		try {
            			int blkalpha = model[modscale*modscale*my + modscale*mz + mx];
            			if(blkalpha > 0) {
            				subalpha = blkalpha;
            				return false;
            			}
            		} catch (ArrayIndexOutOfBoundsException aioobx) {	/* We're outside the model, so miss */
            			return true;
            		}
            	}
            	else {
            		skip = false;
            	}
        		
                /* If X step is next best */
                if((mt_next_x <= mt_next_y) && (mt_next_x <= mt_next_z)) {
                    mx += x_inc;
                    mt = mt_next_x;
                    mt_next_x += mdt_dx;
                    laststep = stepx;
                    if(mx == mxout) {
                        return true;
                    }
                }
                /* If Y step is next best */
                else if((mt_next_y <= mt_next_x) && (mt_next_y <= mt_next_z)) {
                    my += y_inc;
                    mt = mt_next_y;
                    mt_next_y += mdt_dy;
                    laststep = stepy;
                    if(my == myout) {
                        return true;
                    }
                }
                /* Else, Z step is next best */
                else {
                    mz += z_inc;
                    mt = mt_next_z;
                    mt_next_z += mdt_dz;
                    laststep = stepz;
                    if(mz == mzout) {
                        return true;
                    }
                }
            }
            return true;
        }
        public final int[] getSubblockCoord() {
            if(cur_patch >= 0) {    /* If patch hit */
                double tt = cur_patch_t;
                double xx = top.x + tt * direction.x;  
                double yy = top.y + tt * direction.y;  
                double zz = top.z + tt * direction.z;
                subblock_xyz[0] = (int)((xx - fastFloor(xx)) * modscale);
                subblock_xyz[1] = (int)((yy - fastFloor(yy)) * modscale);
                subblock_xyz[2] = (int)((zz - fastFloor(zz)) * modscale);
            }
            else if(subalpha < 0) {
                double tt = t + 0.0000001;
                double xx = top.x + tt * direction.x;  
                double yy = top.y + tt * direction.y;  
                double zz = top.z + tt * direction.z;
                subblock_xyz[0] = (int)((xx - fastFloor(xx)) * modscale);
                subblock_xyz[1] = (int)((yy - fastFloor(yy)) * modscale);
                subblock_xyz[2] = (int)((zz - fastFloor(zz)) * modscale);
            }
            else {
                subblock_xyz[0] = mx;
                subblock_xyz[1] = my;
                subblock_xyz[2] = mz;
            }
            return subblock_xyz;
        }
        /**
         * Get current texture index
         */
        public int getTextureIndex() {
            return cur_patch;
        }
        /**
         * Get current U of patch intercept
         */
        public double getPatchU() {
            return cur_patch_u;
        }
        /**
         * Get current V of patch intercept
         */
        public double getPatchV() {
            return cur_patch_v;
        }
        /**
         * Get unit normal of current patch, facing the viewer (computed on demand; null if not in a patch)
         */
        public Vector3D getPatchNormal() {
            PatchDefinition pd = cur_patch_def;
            if (pd == null) {
                return null;
            }
            patch_normal.set(pd.u);
            patch_normal.crossProduct(pd.v);
            double len = Math.sqrt(patch_normal.innerProduct(patch_normal));
            if (len < 1e-9) {
                return null;
            }
            if (patch_normal.innerProduct(direction) > 0) {
                len = -len;
            }
            patch_normal.x /= len;
            patch_normal.y /= len;
            patch_normal.z /= len;
            return patch_normal;
        }
        /**
         * Light level cache
         * @param idx of light level (0-3)
         */
        public final LightLevels getCachedLightLevels(int idx) {
            return llcache[idx];
        }
        /**
         * Get custom mesh for block, if defined (null if not)
         */
        public final RenderPatch[] getCustomMesh() {
            long key = this.mapiter.getBlockKey();  /* Get key for current block */
            return (RenderPatch[])custom_meshes.get(key);
        }
        /**
         * Save custom mesh for block
         */
        public final void setCustomMesh(RenderPatch[] mesh) {
            long key = this.mapiter.getBlockKey();  /* Get key for current block */
            custom_meshes.put(key,  mesh);
        }

        public final void setCustomRenderData(CustomRendererData crd)
        {
            long key = this.mapiter.getBlockKey();
            custom_renderdata.put(key, crd);
        }
        public final CustomRendererData getCustomRenderData() {
            long key = this.mapiter.getBlockKey();  /* Get key for current block */
            return (CustomRendererData) custom_renderdata.get(key);
        }
    }
    
    public IsoHDPerspective(DynmapCore core, ConfigurationNode configuration) {
        name = configuration.getString("name", null);
        if(name == null) {
            Log.severe("Perspective definition missing name - must be defined and unique");
            hashcode = 0;
        }
        else {
            hashcode = name.hashCode();
        }
        double az = 90.0 + configuration.getDouble("azimuth", 135.0);    /* Get azimuth (default to classic kzed POV) */
        if (az >= 360.0) {
            az = az - 360.0;
        }
        azimuth = az;
        // Get compass azimuth - default to same as true azimuth, but allows for override
        az = 90.0 + configuration.getDouble("compassazimuth", az - 90.0);    /* Get azimuth (default to classic kzed POV) */
        if (az >= 360.0) {
            az = az - 360.0;
        }
        compassazimuth = az;

        double inc;
        inc = configuration.getDouble("inclination", 60.0);
        if(inc > MAX_INCLINATION) inc = MAX_INCLINATION;
        if(inc < MIN_INCLINATION) inc = MIN_INCLINATION;
        inclination = inc;
        int mscale = (int)Math.ceil(configuration.getDouble("scale", MIN_SCALE));
        if(mscale < MIN_SCALE) mscale = MIN_SCALE;
        if(mscale > MAX_SCALE) mscale = MAX_SCALE;
        basemodscale = mscale;
        /* Get max and min height */
        maxheight = configuration.getInteger("maximumheight", Integer.MIN_VALUE);

        minheight = configuration.getInteger("minimumheight", Integer.MIN_VALUE);
        /* Generate transform matrix for world-to-tile coordinate mapping */
        /* First, need to fix basic coordinate mismatches before rotation - we want zero azimuth to have north to top
         * (world -X -> tile +Y) and east to right (world -Z to tile +X), with height being up (world +Y -> tile +Z)
         */
        Matrix3D transform = new Matrix3D(0.0, 0.0, -1.0, -1.0, 0.0, 0.0, 0.0, 1.0, 0.0);
        /* Next, rotate world counterclockwise around Z axis by azumuth angle */
        transform.rotateXY(180-azimuth);
        /* Next, rotate world by (90-inclination) degrees clockwise around +X axis */
        transform.rotateYZ(90.0-inclination);
        /* Finally, shear along Z axis to normalize Z to be height above map plane */
        transform.shearZ(0, Math.tan(Math.toRadians(90.0-inclination)));
        /* And scale Z to be same scale as world coordinates, and scale X and Y based on setting */
        transform.scale(basemodscale, basemodscale, Math.sin(Math.toRadians(inclination)));
        world_to_map = transform;
        /* Now, generate map to world tranform, by doing opposite actions in reverse order */
        transform = new Matrix3D();
        transform.scale(1.0/basemodscale, 1.0/basemodscale, 1/Math.sin(Math.toRadians(inclination)));
        transform.shearZ(0, -Math.tan(Math.toRadians(90.0-inclination)));
        transform.rotateYZ(-(90.0-inclination));
        transform.rotateXY(-180+azimuth);
        Matrix3D coordswap = new Matrix3D(0.0, -1.0, 0.0, 0.0, 0.0, 1.0, -1.0, 0.0, 0.0);
        transform.multiply(coordswap);
        map_to_world = transform;
    }   

    public List<TileFlags.TileCoord> getTileCoords(DynmapWorld world, int x, int y, int z) {
        return getTileCoords(world, x, y, z, 0);
    }

    public List<TileFlags.TileCoord> getTileCoords(DynmapWorld world, int minx, int miny, int minz, int maxx, int maxy, int maxz) {
        return getTileCoords(world, minx, miny, minz, maxx, maxy, maxz, 0);
    }

    @Override
    public MapTile[] getAdjecentTiles(MapTile tile) {
        HDMapTile t = (HDMapTile) tile;
        DynmapWorld w = t.getDynmapWorld();
        int x = t.tx;
        int y = t.ty;
        return new MapTile[] {
            new HDMapTile(w, this, x - 1, y - 1, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x + 1, y - 1, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x - 1, y + 1, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x + 1, y + 1, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x, y - 1, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x + 1, y, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x, y + 1, t.boostzoom, t.tilescale),
            new HDMapTile(w, this, x - 1, y, t.boostzoom, t.tilescale) };
    }

    private static final int corners_by_side[][] = {
        { 1, 3, 7, 5 }, // Top
        { 0, 2, 6, 4 }, // Bottom
        { 0, 1, 3, 2 }, // Left
        { 4, 5, 7, 6 }, // Right
        { 2, 3, 7, 6 }, // Upper
        { 0, 1, 5, 4 }  // Lower
    };

    @Override
    public List<DynmapChunk> getRequiredChunks(MapTile tile) {
        if (!(tile instanceof HDMapTile))
            return Collections.emptyList();
        
        HDMapTile t = (HDMapTile) tile;
        int min_chunk_x = Integer.MAX_VALUE;
        int max_chunk_x = Integer.MIN_VALUE;
        int min_chunk_z = Integer.MAX_VALUE;
        int max_chunk_z = Integer.MIN_VALUE;
        
        /* Make corners for volume: 
         * 0 = bottom-lower-left (xyz), 
         * 1 = top-lower-left (xyZ), 
         * 2 = bottom-upper-left (xYz), 
         * 3 = top-upper-left (xYZ),
         * 4 = bottom-lower-right (Xyz), 
         * 5 = top-lower-right (XyZ), 
         * 6 = bottom-upper-right (XYz), 
         * 7 = top-upper-right (XYZ) */  
        Vector3D corners[] = new Vector3D[8];
        double dx = -basemodscale, dy = -basemodscale;    /* Add 1 block on each axis */
        for(int x = t.tx, idx = 0; x <= (t.tx+1); x++) {
            dy = -basemodscale;
            for(int y = t.ty; y <= (t.ty+1); y++) {
                for(int z = 0; z <= 1; z++) {
                    corners[idx] = new Vector3D();
                    corners[idx].x = x*tileWidth + dx; corners[idx].y = y*tileHeight + dy; corners[idx].z = z*t.getDynmapWorld().worldheight;
                    map_to_world.transform(corners[idx]);
                    /* Compute chunk coordinates of corner */
                    int cx = fastFloor(corners[idx].x / 16);
                    int cz = fastFloor(corners[idx].z / 16);
                    /* Compute min/max of chunk coordinates */
                    if(min_chunk_x > cx) min_chunk_x = cx;
                    if(max_chunk_x < cx) max_chunk_x = cx;
                    if(min_chunk_z > cz) min_chunk_z = cz;
                    if(max_chunk_z < cz) max_chunk_z = cz;
                    idx++;
                }
                dy = basemodscale;
            }
            dx = basemodscale;
        }
        /* Make rectangles of X-Z projection of each side of the tile volume, 0 = top, 1 = bottom, 2 = left, 3 = right,
         * 4 = upper, 5 = lower */
        Polygon[] side = new Polygon[6];
        for (int sidenum = 0; sidenum < side.length; sidenum++) {
            side[sidenum] = new Polygon();
            for (int corner = 0; corner < corners_by_side[sidenum].length; corner++) {
                int cid = corners_by_side[sidenum][corner];
                side[sidenum].addVertex(corners[cid].x, corners[cid].z);
            }
        }
        /* Now, need to walk through the min/max range to see which chunks are actually needed */
        ArrayList<DynmapChunk> chunks = new ArrayList<DynmapChunk>();
        // A model can appear in the tile while its block is in the next chunk
        int reach = HDBlockModels.getMaxReach();
        int margin = (reach + 15) >> 4;
        for(int x = min_chunk_x - margin; x <= max_chunk_x + margin; x++) {
            for(int z = min_chunk_z - margin; z <= max_chunk_z + margin; z++) {
                boolean hit = false;
                for (int sidenum = 0; (!hit) && (sidenum < side.length); sidenum++) {
                    if (side[sidenum].clip(16.0*x - reach, 16.0*z - reach, 16.0*(x+1) + reach, 16.0*(z+1) + reach) != null) {
                        hit = true;
                    }
                }
                //xs += c;
                if(hit) {
                    DynmapChunk chunk = new DynmapChunk(x, z);
                    chunks.add(chunk);
                }
            }
        }
        return chunks;
    }

    static String raytraceError(String world, String perspective, MapIterator iter) {
        StringBuilder message = new StringBuilder("Error while raytracing: world=").append(world)
                .append(", perspective=").append(perspective);
        try {
            message.append(", coord=").append(iter.getX()).append(',').append(iter.getY()).append(',').append(iter.getZ());
            message.append(", ").append(HDBlockModels.describeBlock(iter.getBlockTypeID(), iter.getBlockData()));
            message.append(", fullData=").append(iter.getBlockDataFull());
            message.append(", lighting=").append(iter.getBlockSkyLight()).append(':').append(iter.getBlockEmittedLight());
            message.append(", biome=").append(iter.getBiome());
        } catch (RuntimeException unavailable) {
            // The snapshot read that failed while tracing may also fail here
            message.append(" [incomplete details: ").append(unavailable.getClass().getSimpleName()).append(']');
        }
        return message.toString();
    }

    @Override
    public boolean render(MapChunkCache cache, HDMapTile tile, String mapname) {
        final long startTimestamp = System.currentTimeMillis();
        Color rslt = new Color();
        MapIterator mapiter = cache.getIterator(0, 0, 0);
        DynmapWorld world = tile.getDynmapWorld();
        int tileSize = tile.getTileSize();
        int scaled = 0;
        if ((tile.boostzoom > 0) && MarkerAPIImpl.testTileForBoostMarkers(cache.getWorld(), this, tile.tx * tileSize, tile.ty * tileSize, tileSize)) {
            scaled = tile.boostzoom;
        }
        int sizescale = 1 << scaled;

        /* Build shader state object for each shader */
        HDShaderState[] shaderstate = MapManager.mapman.hdmapman.getShaderStateForTile(tile, cache, mapiter, mapname, sizescale * this.basemodscale);
        int numshaders = shaderstate.length;
        if(numshaders == 0)
            return false;
        /* Check if nether world */
        boolean isnether = world.isNether();
        /* Create buffered image for each */
        DynmapBufferedImage im[] = new DynmapBufferedImage[numshaders];
        DynmapBufferedImage dayim[] = new DynmapBufferedImage[numshaders];
        int[][] argb_buf = new int[numshaders][];
        int[][] day_argb_buf = new int[numshaders][];
        boolean isOpaque[] = new boolean[numshaders];
        int bgday[] = new int[numshaders];
        int bgnight[] = new int[numshaders];

        for(int i = 0; i < numshaders; i++) {
            HDLighting lighting = shaderstate[i].getLighting();
            im[i] = DynmapBufferedImage.allocateBufferedImage(tileSize * sizescale, tileSize * sizescale);
            argb_buf[i] = im[i].argb_buf;
            if(lighting.isNightAndDayEnabled()) {
                dayim[i] = DynmapBufferedImage.allocateBufferedImage(tileSize * sizescale, tileSize * sizescale);
                day_argb_buf[i] = dayim[i].argb_buf;
            }
            isOpaque[i] = !shaderstate[i].getMap().getImageFormat().getEncoding().hasAlpha;
            bgday[i] = shaderstate[i].getMap().getBackgroundARGBDay();
            bgnight[i] = shaderstate[i].getMap().getBackgroundARGBNight();
        }
        // Mark the tiles we're going to render as validated
        for (int i = 0; i < numshaders; i++) {
            MapTypeState mts = world.getMapState(shaderstate[i].getMap());
            if (mts != null) {
                mts.validateTile(tile.tx, tile.ty);
            }
        }
        /* Create perspective state object */
        OurPerspectiveState ps = new OurPerspectiveState(mapiter, cache.createPatchSpill(mapiter), isnether, scaled);

        double xbase = tile.tx * tileSize;
        double ybase = tile.ty * tileSize;
        boolean shaderdone[] = new boolean[numshaders];
        boolean rendered[] = new boolean[numshaders];
        double height = maxheight;

        double heightOff = 0.5;
        if (height == Integer.MIN_VALUE) {    /* Not set - assume world height - 1 */
            if (isnether)
                height = 127;
            else
                height = tile.getDynmapWorld().worldheight - 1;
        }
        else {
            heightOff = 1.5;
            ps.ignoreUntil = maxheight;
        }
		
        double miny = minheight;
        if (miny == Integer.MIN_VALUE) {    /* Not set - assume world height - 1 */
            miny = tile.getDynmapWorld().minY;
        }

        for(int x = 0; x < tileSize * sizescale; x++) {
            ps.px = x;
            for(int y = 0; y < tileSize * sizescale; y++) {
                /* Start at Y=height+0.5, bottom at Y=-0.5 */
                ps.aim(xbase + ((double)x)/sizescale, ybase + ((double)y)/sizescale, height + heightOff, miny - 0.5);
                ps.py = y / sizescale;
                for(int i = 0; i < numshaders; i++) {
                    shaderstate[i].reset(ps);
                }
                try {
                    ps.raytrace(cache, shaderstate, shaderdone);
                } catch (Exception ex) {
                    Log.severe(raytraceError(world.getName(), name, mapiter), ex);
                }
                for(int i = 0; i < numshaders; i++) {
                    if(shaderdone[i] == false) {
                        shaderstate[i].rayFinished(ps);
                    }
                    else {
                        shaderdone[i] = false;
                        rendered[i] = true;
                    }
                    shaderstate[i].getRayColor(rslt, 0);
                    int c_argb = rslt.getARGB();
                    if (c_argb != 0) rendered[i] = true;
                    if (isOpaque[i] && (c_argb == 0)) {
                        argb_buf[i][(tileSize*sizescale-y-1)*tileSize*sizescale + x] = bgnight[i];
                    }
                    else {
                        argb_buf[i][(tileSize*sizescale-y-1)*tileSize*sizescale + x] = c_argb;
                    }
                    if (day_argb_buf[i] != null) {
                        shaderstate[i].getRayColor(rslt, 1);
                        c_argb = rslt.getARGB();
                        if (isOpaque[i] && (c_argb == 0)) {
                            day_argb_buf[i][(tileSize*sizescale-y-1)*tileSize*sizescale + x] = bgday[i];
                        }
                        else {
                            day_argb_buf[i][(tileSize*sizescale-y-1)*tileSize*sizescale + x] = c_argb;
                        }
                    }
                }
            }
        }

        boolean renderone = false;
        /* Test to see if we're unchanged from older tile */
        MapStorage storage = world.getMapStorage();
        for(int i = 0; i < numshaders; i++) {
            long crc = MapStorage.calculateImageHashCode(argb_buf[i], 0, argb_buf[i].length);
            boolean tile_update = false;
            String prefix = shaderstate[i].getMap().getPrefix();

            MapStorageTile mtile = storage.getTile(world, shaderstate[i].getMap(), tile.tx, tile.ty, 0, MapType.ImageVariant.STANDARD);

            mtile.getWriteLock();
            try {
                if(mtile.matchesHashCode(crc) == false) {
                    /* Wrap buffer as buffered image */
                    if(rendered[i]) {
                        mtile.write(crc, im[i].buf_img, startTimestamp);
                    }
                    else {
                        mtile.delete();
                    }
                    MapManager.mapman.pushUpdate(tile.getDynmapWorld(), new Client.Tile(mtile.getURI()));
                    tile_update = true;
                    renderone = true;
                }
                else {
                    if(!rendered[i]) {
                        mtile.delete();
                    }
                }
            } finally {
                mtile.releaseWriteLock();
                DynmapBufferedImage.freeBufferedImage(im[i]);
            }
            MapManager.mapman.updateStatistics(tile, prefix, true, tile_update, !rendered[i]);
            /* Handle day image, if needed */
            if(dayim[i] != null) {
                crc = MapStorage.calculateImageHashCode(day_argb_buf[i], 0, day_argb_buf[i].length);

                mtile = storage.getTile(world, shaderstate[i].getMap(), tile.tx, tile.ty, 0, MapType.ImageVariant.DAY);

                mtile.getWriteLock();
                tile_update = false;
                try {
                    if(mtile.matchesHashCode(crc) == false) {
                        /* Wrap buffer as buffered image */
                        if(rendered[i]) {
                            mtile.write(crc, dayim[i].buf_img, startTimestamp);
                        }
                        else {
                            mtile.delete();
                        }
                        MapManager.mapman.pushUpdate(tile.getDynmapWorld(), new Client.Tile(mtile.getURI()));
                        tile_update = true;
                        renderone = true;
                    }
                    else {
                        if(!rendered[i]) {
                            mtile.delete();
                        }
                    }
                } finally {
                    mtile.releaseWriteLock();
                    DynmapBufferedImage.freeBufferedImage(dayim[i]);
                }
                MapManager.mapman.updateStatistics(tile, prefix+"_day", true, tile_update, !rendered[i]);
            }
        }
        return renderone;
    }

    @Override
    public boolean isBiomeDataNeeded() {
        return need_biomedata;
    }

    @Override
    public boolean isRawBiomeDataNeeded() { 
         return need_rawbiomedata;
     }

    public boolean isHightestBlockYDataNeeded() {
        return false;
    }
    
    public boolean isBlockTypeDataNeeded() {
        return true;
    }
    
    public double getScale() {
        return basemodscale;
    }

    public int getModelScale() {
        return basemodscale;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public List<TileFlags.TileCoord> getTileCoords(DynmapWorld world, int x, int y, int z, int tilescale) {
        int reach = HDBlockModels.getMaxReach();
        return tilesForBox(x - reach, y - reach, z - reach, x + 1 + reach, y + 1 + reach, z + 1 + reach, tilescale, 0);
    }

    @Override
    public List<TileFlags.TileCoord> getTileCoords(DynmapWorld world, int minx, int miny, int minz, int maxx, int maxy, int maxz, int tilescale) {
        int reach = HDBlockModels.getMaxReach();
        // Keep the existing minimum padding and extra tile row for volume updates
        int pad = Math.max(1, reach);
        return tilesForBox(minx - pad, miny - pad, minz - pad, maxx + 1 + reach, maxy + 1 + reach, maxz + 1 + reach, tilescale, 1);
    }

    private List<TileFlags.TileCoord> tilesForBox(int minx, int miny, int minz, int maxx, int maxy, int maxz, int tilescale, int rowsBelow) {
        Vector3D corner = new Vector3D(), projected = new Vector3D();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        int tileSize = tileWidth << tilescale;
        for (int i = 0; i < 8; i++) {
            corner.x = (i & 1) == 0 ? minx : maxx;
            corner.y = (i & 2) == 0 ? miny : maxy;
            corner.z = (i & 4) == 0 ? minz : maxz;
            world_to_map.transform(corner, projected);
            int tx = fastFloor(projected.x / tileSize), ty = fastFloor(projected.y / tileSize);
            minX = Math.min(minX, tx);
            maxX = Math.max(maxX, tx);
            minY = Math.min(minY, ty);
            maxY = Math.max(maxY, ty);
        }
        List<TileFlags.TileCoord> tiles = new ArrayList<>();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY - rowsBelow; y <= maxY; y++) {
                tiles.add(new TileFlags.TileCoord(x, y));
            }
        }
        return tiles;
    }

    private static String[] directions = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" };
    @Override
    public void addClientConfiguration(JSONObject mapObject) {
        s(mapObject, "perspective", name);
        s(mapObject, "azimuth", azimuth);
        s(mapObject, "inclination", inclination);
        s(mapObject, "scale", basemodscale);
        s(mapObject, "worldtomap", world_to_map.toJSON());
        s(mapObject, "maptoworld", map_to_world.toJSON());
        int dir = (((360 + (int)(22.5+compassazimuth)) / 45) + 6) % 8;
        s(mapObject, "compassview", directions[dir]);

    }
    
    private static final int fastFloor(double f) {
        return ((int)(f + 1000000000.0)) - 1000000000;
    }
    
    @Override
    public void transformWorldToMapCoord(Vector3D input, Vector3D rslt) {
        world_to_map.transform(input,  rslt);
    }

    @Override
    public int hashCode() {
        return hashcode;
    }

}
