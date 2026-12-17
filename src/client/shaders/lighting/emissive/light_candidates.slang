// Draws emitters for a surface: from the light grid, from the lights of entities and from the player's hand.
module light_candidates;
import common.noise;
import common.scene_effects;
import lighting.emissive.di_reservoir;
import lighting.emissive.light_grid;

// What light falls on, as far as it decides which emitters matter.
public interface ILightTarget
{
    property float3 position { get; }

    // False for what gets its light from heldLightOnHand.
    property bool takesHeldLight { get; }

    // What emitters are drawn in proportion to. Must be above 0 wherever light of this point of one would show.
    float importanceOf(Emitter emitter, float3 point);
}

// Picks one of a few random emitters, so many from the grid and from entities. The held light always takes part, as it
// is too bright to miss. Needs Feature.EmissiveLights.
public Selection drawEmitters<T : ILightTarget>(T target, uint gridDraws, uint entityDraws, inout Random random)
{
    Selection selection = Selection();
    LightCell cell = LightCell(target.position);
    for (uint draw = 0; draw < gridDraws && !cell.isEmpty(); draw++)
    {
        uint key;
        float probability;
        Emitter emitter = cell.draw(random, key, probability);
        float2 point = random.next2();
        float importance = target.importanceOf(emitter, emitter.samplePoint(point));
        selection.add(random, key, point, importance, importance / (probability * gridDraws));
    }

    entityDraws = min(sceneEffects.entityLightCount, entityDraws);
    for (uint draw = 0; draw < entityDraws; draw++)
    {
        uint key;
        float probability;
        Emitter emitter = drawEntityLight(draw, entityDraws, random, key, probability);
        float2 point = random.next2();
        float importance = emitter.range > 0 ? target.importanceOf(emitter, emitter.samplePoint(point)) : 0;
        selection.add(random, key, point, importance, importance / (probability * entityDraws));
    }

    if (hasHeldLight() && target.takesHeldLight)
    {
        Emitter emitter = heldEmitter();
        float2 point = random.next2();
        float importance = target.importanceOf(emitter, emitter.samplePoint(point));
        selection.add(random, HELD_KEY, point, importance, importance);
    }
    return selection;
}
