// The face map of a layer whose faces greedy meshing has joined into rectangles, as GreedyMesh.java writes it: a word
// per quad of the BLAS, then the cells of all rectangles, row by row.
module greedy_mesh;

// GreedyMesh.SIDE_BITS and FIRST_SHIFT. The word of a BLAS quad has the width and height of its rectangle in cells,
// each minus one, and above them the quad of a face that stands alone or the word at which the cells begin.
static const uint SIDE_BITS = 4;
static const uint SIDE_MASK = (1 << SIDE_BITS) - 1;
static const uint FIRST_SHIFT = 2 * SIDE_BITS;
static const uint SIZE_MASK = (1 << FIRST_SHIFT) - 1;
static const uint VERTICES_PER_QUAD = 4;
static const uint CORNER_MASK = VERTICES_PER_QUAD - 1;

// The vertex of a cell's face that is so many corners around from its lower one.
uint cornerOf(uint cell, uint steps)
{
    return (cell & ~CORNER_MASK) | ((cell + steps) & CORNER_MASK);
}

// One quad of the BLAS: the two triangles of one of vanilla's faces, or of a rectangle of several.
public struct GreedyQuad
{
    uint* words;
    uint word;

    // `faceMap` is GeometryRecord.faceMap, which is 0 for a layer without one.
    public __init(uint2 faceMap, uint quad)
    {
        words = bit_cast<uint*>(faceMap);
        word = words[quad];
    }

    // Whether it stands for more than one of vanilla's faces.
    public bool isJoined()
    {
        return (word & SIZE_MASK) != 0;
    }

    // Which of vanilla's quads one that is not joined is.
    public uint face()
    {
        return word >> FIRST_SHIFT;
    }

    // In cells.
    uint2 size()
    {
        return uint2(word & SIDE_MASK, (word >> SIDE_BITS) & SIDE_MASK) + 1;
    }

    // The vertex at the lower corner of a cell's face, counted from the layer's first. The vertex after it is the next
    // along the row, the one before it the next up the column.
    uint cell(uint2 at)
    {
        return words[(word >> FIRST_SHIFT) + at.y * size().x + at.x];
    }

    // The outside corners of a joined one in the order of a quad's vertices, as GreedyMesh.writeIndices picks them.
    public uint4 corners()
    {
        uint2 last = size() - 1;
        return uint4(cell(0), cornerOf(cell(uint2(last.x, 0)), 1), cornerOf(cell(last), 2),
            cornerOf(cell(uint2(0, last.y)), 3));
    }

    // Which of vanilla's triangles a point on one of its two lies in, and where in that. `half` is 0 for the
    // triangle of its first three corners.
    public uint originalTriangle(uint half, inout float2 barycentrics)
    {
        if (!isJoined())
            return face() * 2 + half;

        // Undo the split into the corners 012 and 230. A point on the far edge belongs to the last cell.
        float2 uv = float2(barycentrics.x + barycentrics.y, barycentrics.y);
        if (half != 0)
            uv = 1 - uv;
        float2 position = saturate(uv) * float2(size());
        uint2 at = min(uint2(position), size() - 1);
        uint lower = cell(at);

        // Any of the face's vertices can be at the cell's lower corner. Turn the point to where the first one is.
        float2 local = position - float2(at);
        if ((lower & 1) != 0)
            local = float2(1 - local.y, local.x);
        if ((lower & 2) != 0)
            local = 1 - local;

        bool upper = local.y > local.x;
        barycentrics = float2(abs(local.x - local.y), upper ? 1 - local.y : local.y);
        return (lower / VERTICES_PER_QUAD) * 2 + (upper ? 1 : 0);
    }
};
