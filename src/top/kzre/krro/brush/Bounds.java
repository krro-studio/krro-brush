package top.kzre.krro.brush;

import top.kzre.krro.util.tile.TiledCanvas;

public final class Bounds {
    public final int minX;
    public final int minY;
    public final int maxX;
    public final int maxY;

    public static final Bounds UNBOUNDED = new Bounds(
            Integer.MIN_VALUE, Integer.MIN_VALUE,
            Integer.MAX_VALUE, Integer.MAX_VALUE);

    public Bounds(int minX, int minY, int maxX, int maxY) {
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
    }

    public static Bounds fromTile(Long tileKey, int tileSize){
        int tx = TiledCanvas.unpackTx(tileKey);
        int ty = TiledCanvas.unpackTy(tileKey);
        return new Bounds(
                TiledCanvas.tileMin(tx, tileSize),
                TiledCanvas.tileMin(ty, tileSize),
                TiledCanvas.tileMax(tx, tileSize),
                TiledCanvas.tileMax(ty, tileSize)
        );
    }

}
