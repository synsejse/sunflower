// What the two passes for the waves of wakes.slang share: the water that they run over, cell by cell.
module wake_field;
import translucency.wakes;

// Both mirrored in Wakes.java.
static const uint MAX_STIRS = 32;
public static const float STEP_SECONDS = 1.0 / 60;

public static const float CELL_BLOCKS = 1.0 / CELLS_PER_BLOCK;

// Something that has moved within the surface since the last frame, from where to where, in blocks from the corner of
// the square. The depths are those of the hollow that it pushes into the water.
public struct Stir
{
    public float2 before;
    public float2 now;
    public float depthBefore;
    public float depthNow;
    public float radius;
};

// WaterContacts, WaterMap and Wakes write it, 1568 bytes.
public struct WakeFrame
{
    // How many cells the square has moved since the last frame.
    public int2 shift;
    public uint steps;
    public uint stirCount;
    // How much later the frame is than the last step.
    public float secondsAhead;
    public Stir stirs[MAX_STIRS];
    // A bit for each block, row by row.
    uint4 water[WAKE_BLOCKS * WAKE_BLOCKS / 128];

    public bool isWater(int2 cell)
    {
        if (any(cell < 0) || any(cell >= int(WAKE_CELLS)))
            return false;
        uint2 block = uint2(cell) / CELLS_PER_BLOCK;
        uint word = (block.y * WAKE_BLOCKS + block.x) / 32;
        return (water[word / 4][word % 4] >> (block.x % 32) & 1) != 0;
    }
};

// Of the water in one cell.
public struct Water
{
    // In blocks above where it rests, and per second.
    public float height;
    public float rise;
    // From 0 to 1.
    public float foam;

    public static Water calm()
    {
        return { 0, 0, 0 };
    }
};
