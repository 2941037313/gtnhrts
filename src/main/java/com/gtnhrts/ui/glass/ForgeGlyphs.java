package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.kit.theme.ForgePalette;

/**
 * 原生像素字形。每行按从左到右排列，斜杠换行，外围留一格作深色描边。
 * W 米白、A 亮金、G 金、g 黄铜、b 青铜、R 亮红、r 暗红、x 暗槽、点为留空。
 */
final class ForgeGlyphs {
    private ForgeGlyphs() {}

    static String compact(Icon icon) {
        return switch (icon) {
            case PLUS, QUEUE_ADD -> "..WA../..AG../WWAGGG/AGGGgg/..Gg../..Gg..";
            case MINUS -> "WWAAAA/AGGGgg";
            case CHECK -> ".....W/....WA/W..WAG/AWWAG./.AGG../..g...";
            case CLOSE -> "WR..RW/RR..RR/.RrrR./.RrrR./Rr..Rr/rr..rr";
            case EDIT -> "....WR/...WGr/..WGg./.WGg../WAg.../Gg....";
            case DOWNLOAD -> "..WW../..AA../G.GG.G/.GGGG./..gg../WAAAAG";
            case PLAY, RESUME -> "W...../WA..../WAGG../WAGG../WG..../g.....";
            case PAUSE -> "WW..WW/AA..AA/AG..AG/GG..GG/Gg..Gg/gg..gg";
            case STOP -> ".WRRR./WRRRRR/RRrrRr/RRrrRr/RRrrrR/.rrrr.";
            case CHEVRON_RIGHT -> ".WA.../..WA../...WA./...Gg./..Gg../.Gg...";
            case CHEVRON_LEFT, BACK -> "...AW./..AW../.AW.../.gG.../..gG../...gG.";
            case CHEVRON_UP -> "..WW../.WAAG./WA..GG/Ag..gg";
            case CHEVRON_DOWN -> "WW..AA/AA..GG/.AGGg./..gg..";
            case MORE -> "W.W.W./G.G.G.";
            case SEARCH, SEARCH_GLOBAL -> ".WW.../W..A../A..G../.GGg../....G./.....g";
            case CLOCK -> ".WWAA./W.W..A/W.WG.G/A....G/A....g/.GGgg.";
            case WARNING -> "..AA../..GG../.GxxG./.GxxG./GGGGGG/GGxxGG";
            case FLUID -> "..WA../..AG../.WAGg./WGGGgg/WGGggb/.ggbb.";
            case ISLAND_DOT -> "..AA../.WGGg./AGGGgg/AGGggb/.ggbb./..bb..";
            case HOME -> "..WW../.WAAG./WAgggG/.W..G./.WGGg./.G..g.";
            case AI_SPARK -> "..W.G./..W.../WWAAGG/.AAGg./..G.../G.g...";
            case CRAFTING -> "WAGGAG/WGxGGg/Axxxxg/WGxGGg/AGxGGg/Gggggg";
            case BLUEPRINTS -> "WAAAAA/W.W..G/W.GG.g/W....g/AGGAGg/Gggggg";
            case STORAGE -> ".WAAA./WGgggG/WGWWGg/AggAgg/Gbbbbg/Gggggg";
            case LINES -> "WW..WA/AG..Gg/.AGGG./..G.../.WWG../.AGg..";
            case SPECIAL_LEAF -> "....WA/..WAGG/.WAGGG/WAGgGg/AGGGg./g.....";
            case ORESIM -> ".WAAA./WAGGGG/WAAAGG/.AGgg./..gg..";
            case TINKERS -> ".WA..G/WGG.Gg/..GGg./.GgGg./Gg..gG/g....g";
            case WORLD -> ".WWAA./WA.A.G/WAAAAG/AGAGgg/G.G.Gg/.Gggg.";
            case BOLT -> "..WWA./.WAG../WAAAGG/..AGG./.GGg../.g....";
            case MENU -> "WAAAAG/....../AAAAAG/....../GGGGgg";
            case SETTINGS -> "..WW../.WAGG./WA..Gg/AG..Gg/.GGgg./..gg..";
            case PALETTE -> ".WAAA./WRRgAG/WgGGGg/AGgWgg/GGg.../.GGg..";
            case CUBE_3D, SHAPE_SINGLE -> "..WA../WAAGGG/WbAGgg/WbAGgg/GbAGgg/..Gg..";
            case MUSIC -> "..WAAA/..A..g/..A..g/.WA.Gg/WGG.gg/Ggg...";
            case SUN -> "..W.../W...G./.WWA.G/.AGG../G...G./..g...";
            case MOON -> ".WA.../Wg..../WG..../AG...G/.GGGGg/..ggg.";
            case TARGET -> "..WA../.AGGG./WW..GG/AG..Gg/.GGgg./..gg..";
            case TRASH -> "..WW../WAAAAG/.A..G./.A.Gg./.G.gg./.Gggg.";
            case REFRESH -> ".WA..A/WA.GAG/W...GG/AA...g/AGG.gG/A..Gg.";
            case SAVE -> "WAAAG./WxxWgG/AGGGgg/AWWWWg/GWggWg/Gggggg";
            case FOLDER -> "WAA.../WggGGG/WAAAAG/AGGGGg/Gggggg";
            case FILTER -> "WAAAAG/.AGGG./..GG../..Gg../..g...";
            case FIT -> "WW..AA/W....A/..GG../..gg../G....g/GG..gg";
            case LOCK -> "..WW../.W..A./.W..G./WAAAAG/AGxxGg/GGGGgg";
            case UNLOCK -> "...WA./..W..A/..G.../WAAAAG/AGxxGg/GGGGgg";
            case TREE -> "..WW../..AG../.WAGG./.G..g./WA..WA/Gg..Gg";
            case LIST -> "W.AAAG/....../A.AAAG/....../G.GGgg";
            case SEND -> "....WA/..WAGg/WWGGGG/.AGgGg/..g.G./....g.";
            case COPY -> "WAAA../W.WAAA/W.W..G/AGG..g/..A..g/..GGgg";
            case DOCK -> "WAAAAA/W..GgG/W..GgG/A..Ggg/Gggggg";
            case ROTATE -> "..WWA./.G...G/.GG..g/W....g/AG..Gg/.Gggg.";
            case BAN -> ".WRRR./WR..RR/R..RRr/R.RR.r/RR..rr/.Rrrr.";
            case COLLAPSE -> "W....A/WA..AG/.A..G./.G..G./GG..Gg/G....g";
            case EXPAND -> "WW..AA/W....A/..WG../..Gg../G....g/GG..gg";
            case PIN -> ".WWAA./..AG../.WGGg./AGGGgg/..Gg../..g...";
            case STAR -> "..WW../..AA../WAAAAG/.AAAG./.AgAg./.g..g.";
            case HEART -> ".W..R./WRRRRR/RRRRrr/.RRrr./..rr..";
            case WORKAREA -> "...WRr/.A.W../WG.WAG/WGWGGg/WxGxGg/Gggggg";
            case TOOLBOX -> "..WW../.A..G./WAAAAG/AGWWGg/ArGgrg/Gggggg";
            case TASK -> "..WW../WAGGAG/W....G/W.AA.g/A.GG.g/Gggggg";
            case QUEUE_NEXT -> "W....W/WA...A/WAGG.G/AGGg.G/Gg...g/g....g";
            case SCAN_STORAGE -> "WA..AA/W....G/.WAAG./.Gggg./G....g/GG..gg";
            case SORT -> ".W..W./WAG.W./.A..G./.G..G./.G.GGg/.g..g.";
            case PATTERN -> "WAAG../WgggAG/W.WW.g/W.AA.g/G.GG.g/Gggggg";
            case STEPS -> "WW..../AG.WA./g..AG./...gg./.AG.../.gg...";
            case MATERIALS -> "WAA.../WggAAG/W....g/A.GG.g/Gggggg";
            case ERROR -> ".WRRR./WRWWRr/RRWWrr/RrWWrr/RRWWrr/.Rrrr.";
            case INFO -> ".WAAA./WGWWGg/AGGGGg/AGWWGg/GGAAgg/.Gggg.";
            case ITEM -> "..WAAG/.WAAGg/WAAAgg/AGGgg./Gggg..";
            case EYE -> ".WWAA./WA..AG/W.WG.G/G.Gg.g/.Gggg.";
            case MACHINE -> "WAAAAG/WxGxGg/AGGGGg/AbWWbg/Gbbbbg/Gg..gg";
            case MULTIBLOCK -> "..WA../..GG../..gg../....../WWGWWG/AGgAGg";
            case STEAM -> ".W.G../W.G.G./.G.G../....../WAAAAG/.Gggg.";
            case FURNACE -> "WAAAAG/Wxxxxg/AGGGGg/A.R..g/GWRRRg/Gggggg";
            case CRAFT_TABLE -> "WWGWWg/Wggggg/AGGGGg/AbWWbg/GbGgbg/G....g";
            case TANK -> ".WAAA./.W..G./.W..g./.WAGg./.AGGg./.Gggg.";
            case DRAWER -> "WAAAAG/WxWWxg/AGGGGg/AxWWxg/Gggggg";
            case BARREL -> ".WAAA./WAAGGG/WGbgGg/AGbgGg/GGGGgg/.gggg.";
            case ME_NETWORK -> ".WAAA./WggggG/WgWWgg/AgGAgg/Gggggg/.gggg.";
            case WORK_RANGE -> "WA..AA/W....G/..GG../..GG../G....g/GG..gg";
            case CLAIM -> "WAAAAG/WrrRrg/WGGrgg/A...../G...../g.....";
            case LINE_CONTINUOUS -> ".W..W./W.AA.G/A.GG.g/.g..g.";
            case LINE_AREA -> "WW..AA/W....G/..WW../..gg../G....g/GG..gg";
            case WRENCH -> "...W.A/...WAG/..WAGg/.WAG../AGg.../gg....";
            case ISLAND -> "..WW../.WAAG./WAGGGg/.Gggg./..gg..";
            case ROUTE -> "WA..AA/AG..Gg/..GG../.G..../.GGGg./....gg";
            case SPEAKER -> "..W.../.WA..G/WAG.Gg/AGG.Gg/.Gg..g/..g...";
            case KEYBOARD -> "WAAAAG/W.G.Gg/A.G.Gg/A.WW.g/Gggggg";
            case SERVER -> "WAAAAG/W.x.Wg/AGGGGg/A.x.Gg/Gggggg";
            case FPS -> "W....G/W...GG/AG.GGg/AGG..g/Gggggg";
            case PING -> ".....W/....WA/...WAG/..AGGG/.AGGgg/GGGggg";
            case MODE_INTERACT -> ".WWAA./W.A..G/WAGAAG/W....G/A....g/.Gggg.";
            case MODE_LINK -> "...WWA/..W..G/.W.AGg/Ag.Gg./G.Gg../ggg...";
            case MODE_FUNNEL -> "WAAAAG/.AGGG./..Gg../..Gg../..GGgg";
            case PROJECTION -> "..WA../.A..G./WAAAAG/W.G..G/AGGGgg/.g..g.";
            case CULL -> "....WR/.WAGRr/AG.RrG/G.Rr.g/.Rrgg./Rr....";
            case DEMOLISH -> "..W..G/..RRG./.RRGG./AGrrgG/.G..G.";
            case REGION -> "WW..AA/W....G/..WW../..AG../G....g/GG..gg";
            case NAVIGATE -> ".....W/...WAA/.WAGG./AGGGg./..GG../..g...";
            case CHUNK_VIEW -> "WAAAAG/W.G..G/AGGGGg/G.G..g/G.G..g/Gggggg";
            case DEVELOPER -> ".W..A./WWGGAA/.Wxxg./.Axxg./GGgggg/.g..g.";
            case FILTER_BLOCK -> "WAAAAG/.AGGG./..Gg../.WAAAG/.Ggggg";
            case GUIDE -> "WWAWWA/W.AA.G/WGAA.G/A.GG.g/GGGGgg/..gg..";
            case OPERATING_MODE -> ".WA.../WWAAGG/....WA/WAAAAG/.Gg.../GGgggg";
            case QUEST_DETECT -> "WAA.../WGA.WA/WA.A.G/AG.A.G/GGGGGg/.....g";
            case QUICK_BUILD -> "WWA.../WAGA../.GGGg./..g.../.g.WAG/g..Ggg";
            case ULTIMINE -> "WAA.../..AGG./.WGGgG/AGg..g/Gg.WA./g.Gggg";
            case SHAPE_LINE -> ".....W/....WA/...WA./..AG../.Gg.../g.....";
            case SHAPE_WALL -> "WWgWWg/AGgGGg/Gggggg/GWAAAg/Gggggg";
            case SHAPE_SURFACE -> "...W../.WAAG./WAGGGG/.GGgg./..g...";
            case SHAPE_BOX -> "..WA../WA..AG/W.AG.G/A.AG.g/G.AG.g/..gg..";
            case SHAPE_ROUND -> ".WWAA./WA..AG/W....G/A....g/GG..gg/.Gggg.";
            case SHAPE_CYLINDER -> ".WWAA./.WGGg./.W..g./.A..g./.Gggg./.Gbbg.";
            case SHAPE_BALL -> ".WWAA./WAAGGG/WAGGGg/AGGggg/GGggbb/.ggbb.";
            case SHAPE_CHAIN -> "WA..AA/AG..Gg/.GGGG./..Gg../..AA../..gg..";
            case SHAPE_STAIR -> "....WA/....AG/..WAGg/..AGgg/WAGggg/Gggggg";
            case SHAPE_TREE_FELL -> "..WA../.WAGg./AGGGgg/..gb.W/..ggAG/..ggg.";
            case SHAPE_FILL_LAKE -> "..WW../.WAGg./.AGGg./..gg../W....A/.GGgg.";
            case SHAPE_FILL_CAVE -> ".WAAA./WG..AG/W..G.G/A.GGGg/G..G.g/Gggggg";
        };
    }

    static String large(Icon icon) {
        return switch (icon) {
            case ITEM -> "......WWAAAA../.....WWAAAAGg./....WWAAAAAGGg/...WWAAAAGGGGg/..WWAAAAGGGGgg/.WWAAAAGGGGggb/WAAAAAAGGGggb./WAGGGGGggggb../AGGGGGGgggb.../Gggggggggb..../bbbbbbbbb.....";
            case FLUID -> "......WW....../......WA....../.....WAAG...../.....WAGG...../....WAGGgg..../...WAGGGGGg.../..WAGGGGGGGg../..WAGGGGGGGg../.WAGGGGGGGGgg./.WAGGGGGGGggb./.WAGGGGGGgggb./..AAGGGggggb../...AGgggggb.../.....bbbb.....";
            case CRAFT_TABLE -> "WAAAAAAAAAAAAG/WGggGggggGgggg/WGggGggggGgggg/WAGGGGGGGGGGGg/WGggGggggGgggg/WgggGggggGgggg/WAAAAAAAAAAAAg/AGgggggggggggg/WGbb.WWWW.bbbg/WGbb..AG..bbbg/AGbb..Gg..bbbg/Ggbb..Gg..bbbg/Ggbb......bbbg/Gggg......gggb";
            case FURNACE -> ".WAAAAAAAAAAG./WAGGGGGGGGGGGg/WGgggggggggggg/WGgxxxxxxxxggg/WGgxxxxxxxxggg/WGgbbbbbbbbggg/WAAAAAAAAAAAAg/AGgbbbbbbbbggg/WGgxxxxxxxxggg/AGgxxRxxxRxggg/GGgxRRxRRRxggg/GggRRAWGWRRggg/Gggrrrrrrrrggg/.Gggggggggggb.";
            case PLUS, QUEUE_ADD -> ".....WWAA...../.....WAGg...../.....WAGg...../.....WAGg...../.....WAGg...../WWWWWWAGAAAAAA/WAAAAAAAAAGGGg/AGGGGGGGGGGggg/GggggGGGgggggb/.....AGGg...../.....AGGg...../.....GGGg...../.....GGgg...../.....gggb.....";
            case MINUS -> "WWWWWWWAAAAAAA/WAAAAAAAAAGGGg/AGGGGGGGGGGggg/Gggggggggggggb";
            case CHECK -> "............WW/...........WAA/..........WAAG/.........WAAGg/........WAAGg./WW.....WAAGg../WAA...WAAGg.../WAAG.WAAGg..../.WAAGAAGg...../..AAGGGg....../...AGGg......./....Gg........";
            case CLOSE -> ".WRR......RRW./WRRRR....RRRRW/WRRRrr..RRRRrR/.WRRRrrRRRRrr./..WRRRRRRRrr../...WRRRRRrr.../....WRRRrr..../....RRRRrr..../...RRRRRRrr.../..RRRrrRRRrr../.RRRrr..RRRrr./RRRrr....RRRrr/RRrr......RRrr/.rr........rr.";
            case WORKAREA -> ".........WRRR./.......RRrrrRr/......WW....../......AAG...../..WA..GgG...../.WAG..GgG..WA./WAGG.WAGG.WAGg/WgggWggggWgggg/WAAAAAAAAAAAAg/WgxWgxWgxWgxWg/Wggggggggggggg/WgbbWAAAGgbbbg/WgbbGxxxGgbbbg/GgggGxxxGggggb";
            case TOOLBOX -> ".....WWAA...../....WggggG..../....G....g..../.WAAAAAAAAAAG./WAAgggggggggGG/WRRrrrrrrrrrRg/WAAAAAAAAAAAAG/WggggWWAAggggg/WgbbgWGGAgbbgg/WggggGGggggggg/AGGggggggggggg/GGGbbbbbbbbbgg/Gggggggggggggb";
            case SEARCH_GLOBAL -> "....WWWA....../..WWAGGGAAG.../.WAG..AG..GA../.WG..WG....Gg./WA..WGg....gG./WAAAAAAGGGGGG./WA..Gg.....gG./AG..GG....GG../.GG..GG..GGg../..GGggGgggAGg./....gggg...AGg/............Gg";
            case PATTERN -> ".WAAAAAAAAA.../WGGgggggggGA../Wg.........Ag./Wg.WAAAA....gG/Wg.WGGgG.WA.gG/Wg.WGggG.GG.gG/Wg.WAAGG....gG/Wg.......WA.gG/Wg.AAAAA.GG.gG/Ag.GGGGg....gG/Ag..........gg/Gggggggggggggg/.bbbbbbbbbbbb.";
            case MACHINE -> ".WAAAAAAAAAAG./WGgggggggggggG/WGxWWWxxWWWxgG/WGxWAGxxWAGxgG/WGxGGGxxGGGxgG/WGgggggggggggG/WAAAAAAAAAAAAg/Wgxxxxxxxxxxgg/WgxxGGWWGGxxgg/WgxxggGGggxxgg/AGgggggggggggg/GGbbbbbbbbbbbg/.GGG......ggg.";
            case TRASH -> ".....WWAA...../....WA..AG..../WAAAAAAAAAAAGG/AGGGGGGGGGGGgg/.AG........gg./.AG.AG.AG..gg./.AG.AG.AG..gg./.AG.AG.AG..gg./.AG.Gg.Gg..gg./.AG.Gg.Gg..gg./.AG.Gg.Gg..gg./.AG........gg./.GGGGGGGGGGgg./..gggggggggg..";
            case DOWNLOAD -> "......WW....../......WA....../......WA....../......AA....../..WA..AG..AA../...WA.GG.AG.../....WAGGGG..../.....AAGg...../......Gg....../W............A/WG..........Gg/WAAAAAAAAAAAGg/Gggggggggggggg";
            case EDIT -> "...........WR./..........WRRr/.........WGRr./........WAGg../.......WAGg.../......WAGg..../.....WAGg...../....WAGg....../...WAGg......./..WAGg......../.WAGg........./.AGg........../.Gg.........../g.............";
            case LOCK -> ".....WWAA...../...WWAGGAGG.../...WA....GG.../...WG....Gg.../...WG....Gg.../.WWAAAAAAAAAG./.WGGGGGGGGGGg./.WGgggxxggggg./.WGggxxxxgggg./.WGgggxxggggg./.AGgggxxggggg./.AGgggggggggg./.GGGGGGGGGGgg./..gggggggggg..";
            case UNLOCK -> ".......WWAA.../.....WWAGGAGG./.....WA....GG./.....WG....Gg./.....WG......./.WWAAAAAAAAAG./.WGGGGGGGGGGg./.WGgggxxggggg./.WGggxxxxgggg./.WGgggxxggggg./.AGgggxxggggg./.AGgggggggggg./.GGGGGGGGGGgg./..gggggggggg..";
            case PIN -> "..WWAAAAAAAA../..AGGGGGGGgg../....GAAAAg..../....GAGGGg..../....GAGGGg..../...WAAAGGGg.../..WAAAGGGGGg../.AAAAAAAAAAAg./.GGGGGGGGGggg./......AG....../......Gg....../......Gg....../......Gg....../......g.......";
            default -> null;
        };
    }

    static String regular(Icon icon) {
        return switch (icon) {
            case HOME -> "....WW..G./...WAAG.G./..WAAGGGg./.WAGgggGgg/WAGb...bgG/.W......G./.W.GGGG.G./.W.Gbbg.G./.A.Gbbg.g./.GGG..Ggg.";
            case AI_SPARK -> "....W...G./....W..WGW/..WWAA..G./..WAAAG.../WWAAWAGGgg/.AAGGggg../..AGGg..../.G.Gg...../GAG.g...../.G..g.....";
            case CRAFTING -> "WAAAAAAAAA/WGGxGGxGGg/WGGxGGxGGg/Axxxxxxxxg/AGGxGGxGGg/AGGxGGxGGg/Gxxxxxxxxg/GGGxGGxGGg/GGGxGGxGGg/gggggggggg";
            case BLUEPRINTS -> "WWAAAAAAA./W.GGGGGG.A/W.G...g..G/W.G.W.g..G/W.G.WGG..G/A.G....G.G/A.GGGGGG.G/AGGGGGGGgG/Gg......gb/.gggggggg.";
            case STORAGE -> ".WAAAAAAG./WGGGGGGGGg/Wbbbbbbbbg/WgggWWgggg/AGGGAAAGGg/WbbbGGbbbg/Wggggggggg/AGgggggggb/Gbbbbbbbbg/gggggggggb";
            case LINES -> "WWA....WWA/WGg....WGg/AGg....AGg/.g......g./.GGGGGGGg./....G...../....A...../...WWA..../...WGg..../...AGg....";
            case SPECIAL_LEAF -> ".......WWA/....WAAGGG/..WAAGGGgG/.WAGGGgGgg/WAGGGgGGg./WAGGgGGgg./AGGgGGgg../.GgGgg..../.g......../b.........";
            case ORESIM -> "..WWAAAA../.WAGgggAG./WAGGGGGGgG/WWAGGGGAAG/.A.GggG.g./..G.Gg.g../...Gggg.../....Gg....";
            case TINKERS -> "..WA....../.WWAA...Ag/WAGGGG.Agg/.GGgG.Ggb./...b.Ggg../....Ggg.../...Ggbgg../..Ggb..gg./.Ggb....gG/Ggb......g";
            case WORLD -> "...WWAA.../.WAG..GAg./.WG.GG.Gg./WA.G..G..g/WAGGGGGGGg/AAGGGGGGGg/AG.G..G..g/.GG.GG.Gg./.gGg..ggb./...gggg...";
            case PLAY -> ".W......../.WWA....../.WAAA...../.WAAAGG.../.WAAAGGGg./.AAGGGGgg./.AGGGgg.../.GGgg...../.Gg......./.g........";
            case RESUME -> "W.....W.../WW....WA../WAA...WAG./WAAG..WAGG/WAAGG.WAGg/AGGGg.AGGg/AGGg..AGGg/GGg...GGg./Gg....Gg../g.....g...";
            case PAUSE -> ".WWA..WWA./.WAA..WAA./.WAG..WAG./.WGG..WGG./.AGG..AGG./.AGG..AGG./.AGg..AGg./.GGg..GGg./.Ggg..Ggg./.ggg..ggg.";
            case CLOCK -> "...WWWA.../.WWAAAGGG./.W..W...g./WA..W....G/WA..W....G/WG..AAG..G/AG.......g/.G......g./.GGgggggg./...gggg...";
            case WARNING -> "....WW..../....AA..../...WGGG.../...GxxG.../..GGxxGG../..GGxxGG../.GGGGGGGG./.GGGxxGGG./AGGGxxGGGg/Gggggggggg";
            case FLUID -> "....WW..../....WA..../...WAGG.../...WAGg.../..WAGGGg../.WAGGGGGg./.WAGGGGgg./.AAGGGggb./..GGggbb../...gggb...";
            case STOP -> ".WWRRRRRR./WRRRRRRRRr/WRRrrrrrrr/RRrrrrrrrr/RRrrrrrrrr/RRrrrrrrrr/RRrrrrrrrr/Rrrrrrrrrr/Rrrrrrrrrr/.rrrrrrrr.";
            case BOLT -> "....WWAAA./...WAAAG../..WAAAG.../.WAAGG..../.WAGGGGGGg/AGGGGGGGg./....GGGg../...GGgg.../..Ggg...../.gg.......";
            case SEARCH -> "..WWAA..../.WA..GG.../WA....GG../W..W...g../A.....Gg../AG....Gg../.GG..Ggg../..GGggAGg./.......AGg/........Gg";
            case MENU -> "WWAAAAAAAA/AGGGGGGGGg/........../WWAAAAAAAA/AGGGGGGGGg/........../WAAAAAAAAA/Gggggggggg";
            case CHEVRON_LEFT -> "......WW../.....WWA../....WWA.../...WAA..../..WAA...../..AGG...../...GGg..../....GGg.../.....Ggg../......gg..";
            case CHEVRON_RIGHT -> "..WW....../..AWW...../...AWW..../....AAW.../.....AAW../.....GGA../....gGG.../...gGG..../..ggG...../..gg......";
            case CHEVRON_UP -> "....WW..../...WWAA.../..WWAAAG../.WWA..AGG./WWA....AGG/AG......Gg/g........g";
            case CHEVRON_DOWN -> "W........A/WW......AA/WWA....AGG/.WAA..AGG./..AAGGGg../...AGGg.../....gg....";
            case SETTINGS -> "....WW..../.WA.GG.WA./.WGGGGGGG./..GG..Gg../WAG....GGg/AGG....ggg/..GG..gg../.AGGggGgg./.Gg.gg.gg./....gg....";
            case PALETTE -> "...WWAAA../.WWggggGG./.WgRRgggGg/WGgRRgWWgg/WGggggWWgg/AGggGGgggb/AGggGGg.../.GGgggg.../..gggggg../....ggg...";
            case CUBE_3D, SHAPE_SINGLE -> "....WW..../..WAAGGG../WAGGGGGGgg/WgggAAGggg/WbbgAGgggb/WbbgAGgggb/WbbgAGgggb/GgbgAGgggg/..ggGGgg../....gg....";
            case ISLAND_DOT -> "...WWAA.../.WWAAAGGG./.WAAAGGGg./WAAAGGGGgg/WAAGGGGGgg/AGGGGGGggg/GGGGGgggbb/.GGgggggb./.gggggbbb./...gbbb...";
            case CLOSE -> "WR......RW/WRR....RRW/.WRR..RRR./..WRRRRr../...RRrr.../...RRrr.../..RRrrrr../.RRrr.rrr./RRrr...rrr/rr......rr";
            case CHECK -> "........WW/.......WAA/......WAAG/.....WAAG./WW..WAAG../WAAWAAG.../.AAGGG..../..GGg...../...g......";
            case PLUS, QUEUE_ADD -> "....WA..../....WA..../....WA..../....WA..../WWWWWWAAAA/AGGGGGGGgg/....Gg..../....Gg..../....Gg..../....Gg....";
            case MINUS -> "WWWWAAAAAA/AGGGGGGGgg";
            case MUSIC -> "....WWAAAA/....AGGGGg/....A....g/....A....g/....A....g/....A..Ggg/..WWA.GGgg/.WAGG.GGgb/AGGgg..bb./.ggg......";
            case SUN -> "....WW..../.A..GG..A./..G....G../...WAAG.../WG.WAGG.Gg/AG.AGGg.Gg/...GGgg.../..g....g../.g..gg..g./....gg....";
            case MOON -> "...WWA..../..WA....../.WAG....../WAGg....../WAGg....../AGGg.....A/AGGgg...AG/.GGGggggg./..GGGGgg../...gggg...";
            case TARGET -> "....WW..../..WAAAAA../.WG.WA.gG./.A......G./WWA.WW.GGG/AAAGGG.Ggg/.G......g./.GG.Gg.gg./..Gggggg../....gg....";
            case TRASH -> "...WWWA.../WAAAAAAAGG/AGGGGGGGgg/.A......g./.A.G..G.g./.A.G..G.g./.A.G..G.g./.G.g..g.g./.GGGGGGGg./..gggggg..";
            case EDIT -> ".......WR./......WRRr/.....WGRr./....WAGg../...WAGg.../..WAGg..../.WAGg...../WAGg....../WGg......./g.........";
            case REFRESH -> "...WWAA..G/.WWA..AGGG/.WA....GGG/WA....GGGG/WG......../........Gg/AAAA....Gg/AGG....GG./AGGG..GGg./A..GGgg...";
            case SAVE -> "WAAAAAAAG./WGxxxxWAgG/WGxxxxWAgG/AGxxxxWAgG/AGgggggggG/AGGGGGGGgg/GGWWWWWWgg/GGWggggWgg/GGWAAAAAgg/Gggggggggg";
            case FOLDER -> "WWAAA...../WGGAGGggg./WGgggggggg/WAAAAAAAAA/WGGGGGGGGg/AGGGGGGGGg/AGGGGGGGGg/AGGGGGGGgg/Gggggggggg";
            case FILTER -> "WWAAAAAAAA/WGGGGGGGGg/.AGGGGGgg./..AGGGgg../...AGGg.../....Ag..../....Ag..../....Gg..../....g.....";
            case FIT -> "WWAA..AAAA/WG......Ag/W...AA...g/W..A..G..g/..A....G../..G....g../G..G..g..g/G...Gg...g/GG......gg/GGgg..gggg";
            case MORE -> "WW..WW..WW/AG..AG..AG";
            case LOCK -> "...WWAA.../..WA..AG../..WG..Gg../..WG..Gg../.WAAAAAAG./.AGGxxGGg./.AGGxxGGg./.AGGGxggg./.GGGGGGgg./.gggggggb.";
            case UNLOCK -> "....WWAA../...WA..AG./...AG..Gg./...AG...../.WAAAAAAG./.AGGxxGGg./.AGGxxGGg./.AGGGxggg./.GGGGGGgg./.gggggggb.";
            case TREE -> "...WWWW.../...WGGg.../...AGGg.../....GG..../.AAAAAGGg./.A......g./WWWG..WAAA/WGGg..WGGg/AGGg..AGGg";
            case LIST -> "WW.AAAAAAA/AG.GGGGGgg/........../WA.WAAAAAA/Gg.AGgGggg/........../AG.AAAAAAG/gg.Ggggggg";
            case SEND -> "........WA/......WAGg/....WAAGgG/..WAAAGggG/WWAAGGggGg/.AGGGg..Gg/...AG..Gg./...G..Gg../...g.Gg.../.....g....";
            case COPY -> "WWAAAAAA../W......G../W.WAAAAAAG/W.W......G/W.W......G/A.A......g/G.A......g/GGG......g/..G......g/..GGgggggg";
            case DOCK -> "WWAAAAAAAA/WggggggGgg/Wb....gGbg/Wb....gGbg/Wb....gGbg/Wb....gGbg/Ab....gGbg/AbbbbbgGbg/GGgggggggg";
            case ROTATE -> "....WWAA../..GWA..AG./..GG....AG/..GGG....g/..AAAG...g/W........g/WA......Gg/.AG....GG./..AGGGGg../....gg....";
            case BAN -> "...WWRR.../.WRR..RRR./.RR...RRr./RR...RR..r/RR..RR...r/R..RR...rr/R.RR....rr/.RR....rr./.RRR..rrr./...rrrr...";
            case COLLAPSE -> "WW......AA/.WA....AG./..AA..GG../WAAG..GGgg/........../........../AAGG..GGgg/..GG..Gg../.AG....Gg./AG......gg";
            case EXPAND -> "WWAA..AAAA/WA......AG/W.A....G.G/W..G..G..g/........../........../G..G..G..g/G.G....g.g/GG......gg/GGgg..gggg";
            case PIN -> "..WWAAAA../...WGGg.../...WGGg.../..WAGGGg../.AAGGGGGg./.GGGGGggg./....Wg..../....Ag..../....Gg..../....g.....";
            case DOWNLOAD -> "....WW..../....WA..../....AA..../.WW.AA.AA./..WAGGGG../...AGGG.../....Gg..../W........G/WAAAAAAAGG/Gggggggggg";
            case STAR -> "....WW..../....WA..../...WAAG.../WWWAAAAGGG/.WAAAAAGG./..WAAAGG../..AAAGGG../..AGGgGg../.AGg..GGg./.g......g.";
            case HEART -> ".WWA..WAA./WWRRRRRRRr/WRRRRRRRrr/WRRRRRrrrr/.RRRRRrrr./..RRRrrr../...RRrr.../....rr....";

            case WORKAREA -> "......WRRr/......Wggg/..WA..Wb../.Wgg..Wb../WAGgWAWb../WgggGGGGgg/Wxxgxxgxxg/WGGGGGGGGg/WbbWAAAbbg/GggGbbGggg";
            case TOOLBOX -> "...WWAA.../..WG..Gg../.WAAAAAAG./WGGggggGGg/WRrrrrrrRg/WAAGWWGGgg/WGggAGgggb/WGgggggggb/GGbbbbbbgg/Gggggggggb";
            case SEARCH_GLOBAL -> "..WWWA..../.WA.GAG.../WA..G.Gg../WAAGGGGg../AG..G.Gg../.GG.GGG.../..GGGgAG../.......AG./........Gg";
            case TASK -> "...WWWG.../.WWAGGGAA./.WgggggGg./.W.WA...g./.W...GG.g./.A.WA...g./.A...GG.g./.A.GGGG.g./.G......g./.GGgggggg.";
            case BACK -> "....WA..../...WA...../..WA....../.WAAAAAAAA/WWGGGGGGGg/.AG......./..AG....../...Gg...../....gg....";
            case QUEUE_NEXT -> "W.......WA/WW......WA/WAA.....WA/WAAGG...AG/WAGGGgg.AG/AGGGGgg.AG/AGGgg...Gg/GGg.....Gg/Gg......gg/g.......gg";
            case SCAN_STORAGE -> "WWG....WAA/W........G/W.WAAAAG.G/..Wggggg../..WGWWgg../..AGGGgg../..Gbbbbg../G.GGgggg.g/G........g/Ggg....ggg";
            case SORT -> "..WW...GA./.WAAG..GA./WAGAGG.GA./..AG...GA./..AG...Gg./..AG...Gg./..AG...Gg./..AG.AGggg/..Gg..GGg./..gg...g..";
            case PATTERN -> "WWAAAAAA../WggggggGA./W.WWW..ggA/W.WGW...gG/W.WWW...gG/A....GG.gG/A.GG.GG.gG/A.......gg/GGGGGGGGgg/.gggggggb.";

            case STEPS -> "...WW...../..WAA..WW./..AGG..WA./..AGG..AG./..Gg...AG./......AGG./.WW...gg../.AG...GG../.gg...gg..";
            case MATERIALS -> "WWAAA...../WGGGWAAAA./WGggGGgggG/W........G/W.AAAAGG.G/A........g/A.GGGGGG.g/G........g/GGgggggggg";
            case ERROR -> "..WWRRRR../.WRrrrrrR./WRWWrrWWrr/WRrWRRWrrr/RRrrWWrrrr/RRrrWWrrrr/RRrWRRWrrr/RrWWrrWWrr/.Rrrrrrrr./..rrrrrr..";
            case INFO -> "...WWAA.../.WWGGGGAG./.WG.WW.Gg./WGG.GG.GGg/WGG.AA.GGg/AGG.GG.Ggg/AGG.GG.Ggg/.GG.AA.Gg./.GGgggggg./...gggg...";
            case ITEM -> "....WWAAA./...WAAGGGg/..WAAGGGgG/.WAAGGGggg/WAAAAAGGgb/AGGGGGGbb./Gggggggb../bbbbbbb...";
            case EYE -> "...WWAA.../.WWA..AGG./WA..WG..GG/W..WGg...g/AG..gg..gg/.AG....gg./...Gggg...";

            case MACHINE -> ".WAAAAAAG./WggggggggG/WbWWggWWbG/WbAGggAGbg/Wggggggggg/WbbGWWGbbg/WggGggGggg/AGbbbbbbGg/Gggggggggg/.gg....gg.";
            case MULTIBLOCK -> "...WAAA.../...WGGg.../...AGGg.../...Gggg.../........../WWAAAWWAAA/WGGGgWGGGg/WggggWgggg/GbbbgGbbbg/GggggGgggg";
            case STEAM -> "..A..A..A./.W..W..W../.G..G..G../..G..G..G./........../WAAAAAAAGG/AGGgggggGg/.Gg....gg./..GGgggg..";
            case FURNACE -> "WAAAAAAAAA/Wggggggggg/Wgxxxxxxgg/Wgxxxxxxgg/AGGGGGGGGg/AGxxxxxxgg/AGxRxxRxgg/GGRRAGRrgg/Ggrrrrrrgg/Gggggggggg";
            case CRAFT_TABLE -> "WAAAAAAAAG/WggGggGggg/Wbgggggbbg/AGGGGGGGgg/Wggggggggg/Wb.GWWG.bg/Wb..GG..bg/Wb..Gg..bg/Wb..gg..bg/Gg......gb";
            case TANK -> "..WAAAAA../.WGgggggG./.W......g./.A......g./.A..WW..g./.AWAGGAAgg/.AGGGGggg./.GGGggggg./.Gbbbbbgg./..gggggg..";
            case DRAWER -> "WAAAAAAAAA/WgggWWgggg/WgggAAgggg/Wbbbbbbbbg/AGGGGGGGgg/AGggWWgggg/AGggAAgggg/GGbbbbbbgg/Gggggggggg";
            case BARREL -> "..WWAAAA../.WggggggG./WAAAAAAAAG/WgGbGgGbGg/WgGbGgGbGg/WgGbGgGbGg/AGgbGgGbGg/GGGGGGGGGg/.Gggggggg./..gggggg..";
            case ME_NETWORK -> ".WWAAAAAA./Wggggggggg/WbWAAAAAbg/WbW....Gbg/WbA.WG.Gbg/WbA.Gg.Gbg/AbG....Gbg/GbGGGGGgbg/Gggggggggg/.gggggggg.";
            case WORK_RANGE -> "WWGG..WWAA/W........G/G..G..G..G/..GGGGGG../..G....G../..G....G../..GGGGGG../G..G..G..g/G........g/GGgg..GGgg";
            case CLAIM -> "W.WWWW..../WAARRRAAAA/WGRRRrrRrG/WGRrrRRRrg/WGGgggRRrg/A.....GGgg/A........./G........./G........./g.........";
            case LINE_CONTINUOUS -> ".WWA..WAA./W..AGG..AG/A...GG...g/A..G..G..g/G.GG..Gg.G/.GG....Gg.";
            case LINE_AREA -> "WWAA..WWAA/W........G/W..WWAA..G/..WA..AG../..A....G../..G....G../..GG..GG../G..Gggg..g/G........g/GGgg..GGgg";
            case WRENCH -> "......W.../.....WA..W/.....WA..A/.....WAAAG/....WAGGGg/...WAGggg./..WAGg..../.WAGg...../WGGg....../Ggg.......";

            case ISLAND -> ".....WW.../...WWAAG../..WAAGGGG./.WggggggGg/WAAGGGGGgg/.GGbbbbbG./..Ggbbgg../...Ggbg.../....gg....";
            case ROUTE -> "..WA...WA./.WWAG..WG./.GbbG..Gg./..gg...Gg./..G..ggg../..GGgg..../......WW../.....WGgG./.....AGgg./......gg..";
            case SPEAKER -> "....WW..../...WA...A./..WAA....G/WWAAG.G..G/WGGGG..G.G/AGGGg..G.g/GGGgg.G..g/..Ggg....g/...Gg...g./....g.....";
            case KEYBOARD -> "WAAAAAAAAA/WggggggggG/W.W.W.W.WG/Wggggggggg/A.W.W.W.Gg/Aggggggggg/G.WWWWWW.g/Gggggggggg";
            case SERVER -> "WAAAAAAAAA/WGgxgxxWGg/AGGGGGGGgg/WAAAAAAAAA/WGgxgxxWGg/AGGGGGGGgg/WAAAAAAAAA/WGgxgxxWGg/Gggggggggg";
            case FPS -> "WA......WA/WG......Gg/AG....WGgg/AG.A..GGgg/AGGAGG...g/AAG.G....g/G........g/GGgggggggg";
            case PING -> "........WW/........WA/......W.WA/......A.AA/....W.A.AA/....A.G.GG/..W.G.G.GG/..A.G.G.Gg/W.G.G.g.gg/G.g.g.g.gg";

            case MODE_INTERACT -> "...WWAA.../..WAAAGG../.W..AG..G./.W..AG..G./.WGGGGGGg./.W......g./.A......g./.A......g./..GG..gg../...Gggg...";
            case MODE_LINK -> "......WWA./.....WA.AG/....WA...g/...gA..GGg/..g..AGgg./.GG.AAg.../Gg.GG..G../g...G.G.../G..GGg..../.gggg.....";
            case MODE_FUNNEL -> "WWAAAAAAAA/WG......Gg/AGGGGGGGgg/.AGGGGGgg./..GGGGgg../...GGgg.../....Gg..../....GGGGGg/.....ggggg";
            case PROJECTION -> "...G..G.../..W....G../.W......G./WA......GG/WAGGGGGGGg/.G......g./.G..AA..g./.G..GG..g./.Gggggggg./..gg..gg..";
            case CULL -> "...WWAA..R/.WWA..AGRr/WA.....Rrg/AG..W.Rr.G/AG.GGRr..G/AG..Rr..Gg/.G.Rr..gg./..RrGgg.../.Rr......./r.........";
            case DEMOLISH -> "....WA...G/...WAA..G./...RRR.G../..RRrrG.../.GggggRr../GgRRRRRrr./.Ggggggg../..Gg..gg../...g..g...";
            case REGION -> "WWA.AAA.AA/W........G/W........G/...WWAA.../W..WGGg..G/G..AGGg..g/...Gggg.../G........g/G........g/Ggg.Ggg.gg";
            case NAVIGATE -> "........WW/......WAAG/....WAAGGg/..WAAGGGg./WWAAGGGgg./.GGGGGgg../...GGGg.../....GGg.../....Gg..../....g.....";
            case CHUNK_VIEW -> "WAAAAAAAAA/W..G..G..G/W..G..G..G/AGGGGGGGGG/G..G..G..G/G..G..G..G/GGGGGGGGGg/G..G..G..g/G..G..G..g/Gggggggggg";
            case DEVELOPER -> ".W......A./..GWWAAG../..WGGGGg../WWAGGGGgAA/..WGxxGg../GGWGxxGgGG/..WGxxGg../GGAGGGggGg/..Gggggg../.G......g.";
            case FILTER_BLOCK -> "WAAAAAAAGG/.WAGGGGgg./..AAGGgg../...Gggg.../....Gg..../....Gg..../.WWWGGAAA./.WGGGGGGg./.Gggggggg.";
            case GUIDE -> ".WWW..WWW./WGGGWAGGGg/W..GAAG..G/WGG.AA.GGg/W..GAAG..g/WGG.AA.GGg/AG..GG...g/GGGGGGGGGg/....gg....";
            case OPERATING_MODE -> "..WW....../WWWWAAAAAA/..Gg....../.......WA./WAAAAAAAGG/.......Gg./...AG...../GGGGGGGGgg/...gg.....";
            case QUEST_DETECT -> "WWWWAA..../W..GAG..../W.A..A.WA./WA...AA..G/W...WA...G/W...AG...g/W....GG.Gg/AAGGGGGg../.......AG./........Gg";
            case QUICK_BUILD -> ".WWAAA..../.WWAAGG.../.WAGGGGg../.GGGGGggb./....Gg..../...Gg...../..Gg..WWWA/.Gg...WGGg/Gg....Gggg";
            case ULTIMINE -> ".WWAAgg.../....AAGg../...WAGGGg./..WAGg..gG/.WAGg....g/WAGg..WW../AGg..WGGG./Gg...Gggb./....ggbb..";

            case SHAPE_LINE -> "........WA/.......WGg/......WGg./.....WGg../....WGg.../...WGg..../..WGg...../.WGg....../WGg......./Gg........";
            case SHAPE_WALL -> "WWWWGWWWWW/WGGGgWGGGg/gggggggggg/WGWGGGGgWG/AGAGGGGgAg/gggggggggg/AGGGgAGGGg/GggggGgggg";
            case SHAPE_SURFACE -> "....WW..../..WWAAGG../WWAAGGGGGg/AGGGGGGggg/..GGgggg../....gg....";
            case SHAPE_BOX -> "....WW..../..WW..AG../WA......GG/W.GG..GG.g/W...GG...g/W...AG...g/W...AG...g/GG..AG..gg/..GGAGgg../....gg....";
            case SHAPE_ROUND -> "...WWAA.../.WW....AG./.W......G./WA......GG/W........G/A........g/AG......Gg/.G......g./.GG....gg./...Gggg...";
            case SHAPE_CYLINDER -> "..WWAAAA../.WA....AG./.WAGGGGGg./.A......g./.A......g./.A......g./.G......g./.GGgggggg./.GG....gg./..GGgggg..";
            case SHAPE_BALL -> "...WWAA.../.WWAAGGGG./.WAAAGGGg./WAWAGGGGGg/WAAGGGGGgg/AGGGGGGggb/GGGGGgggbb/.GGggggbb./.ggggbbbb./...bbbb...";
            case SHAPE_CHAIN -> "WWAA...WAA/W..G...W.G/A..G...G.g/AGGGGWAGgg/....Gg..../....Gg..../...WAAA.../...W..g.../...G..g.../...Gggg...";
            case SHAPE_STAIR -> ".......WWA/.......WAG/.....WAGGg/.....WGGgg/...WAGGGgg/...AGGGggb/.WAGGGgggb/.AGGGgggbb/GGGGgggbbb/Gggggggggg";
            case SHAPE_TREE_FELL -> "...WA...../..WAGG..../.WAGGGg.../..WGgg..../.AGGGgg.../AGGGgggb../...gb..W.A/...gb.WAGG/...gb.AGg./..GgggGg..";
            case SHAPE_FILL_LAKE -> "....WW..../...WAGG.../...WAGg.../..WAGGgg../..AGGGgg../...GGgg.../WA......AA/.AAGGGGGg./..GGgggg..";
            case SHAPE_FILL_CAVE -> "...WWAA.../.WWAGGAGG./.WGG..GGg./WAG....GGg/AG..A...Gg/AG.GGG..gg/Gg..G...gg/GgGGGGGGgg/Gggggggggg";
        };
    }

    static int[] pixels(String pattern, int size) {
        int[] pixels = new int[size * size];
        String[] rows = pattern.split("/");
        int top = (size - rows.length) / 2;
        if (top < 1) throw new IllegalArgumentException(pattern);
        for (int row = 0; row < rows.length; row++) {
            String marks = rows[row];
            if (marks.length() != size - 2) throw new IllegalArgumentException(marks);
            for (int i = 0; i < marks.length(); i++) {
                int index = (top + row) * size + 1 + i;
                pixels[index] = switch (marks.charAt(i)) {
                    case '.' -> 0;
                    case 'x' -> ForgePalette.SHADOW;
                    case 'W' -> ForgePalette.TEXT;
                    case 'A' -> ForgePalette.GOLD_HOVER;
                    case 'G' -> ForgePalette.GOLD;
                    case 'g' -> ForgePalette.BRASS;
                    case 'b' -> ForgePalette.BRONZE;
                    case 'R' -> ForgePalette.RED;
                    case 'r' -> ForgePalette.RED_FILL;
                    default -> throw new IllegalArgumentException(marks);
                };
            }
        }
        // 只描四邻域，斜线和转角不膨胀。内凹的孔仍保留暗色边线。
        for (int y = 1; y < size - 1; y++) {
            for (int x = 1; x < size - 1; x++) {
                int c = y * size + x;
                if (pixels[c] == 0 || pixels[c] == ForgePalette.SHADOW) continue;
                outline(pixels, c - 1);
                outline(pixels, c + 1);
                outline(pixels, c - size);
                outline(pixels, c + size);
            }
        }
        return pixels;
    }

    private static void outline(int[] pixels, int index) {
        if (pixels[index] == 0) pixels[index] = ForgePalette.SHADOW;
    }
}
