package net.ucucraft.auth.lobbyserver;

import java.util.Map;

/** The UCUCraft logo as a wall of blocks: a row of text for each row of blocks, a letter for each block. Made from the item pack's logo.png. */
final class HubLogo {

    static final Map<Character, String> BLOCKS = Map.ofEntries(
        Map.entry('a', "minecraft:snow_block"),
        Map.entry('b', "minecraft:packed_ice"),
        Map.entry('d', "minecraft:light_blue_concrete"),
        Map.entry('e', "minecraft:light_blue_wool"),
        Map.entry('f', "minecraft:clay"),
        Map.entry('g', "minecraft:light_blue_concrete_powder"),
        Map.entry('i', "minecraft:cyan_terracotta"),
        Map.entry('l', "minecraft:black_concrete"),
        Map.entry('m', "minecraft:gray_concrete"),
        Map.entry('n', "minecraft:blackstone"),
        Map.entry('o', "minecraft:deepslate_tiles"),
        Map.entry('p', "minecraft:blue_concrete"),
        Map.entry('r', "minecraft:lapis_block"),
        Map.entry('s', "minecraft:magenta_concrete"),
        Map.entry('t', "minecraft:magenta_wool"),
        Map.entry('u', "minecraft:purple_concrete"),
        Map.entry('v', "minecraft:green_concrete"),
        Map.entry('x', "minecraft:green_terracotta"),
        Map.entry('y', "minecraft:white_concrete"),
        Map.entry('z', "minecraft:light_gray_wool"),
        Map.entry('A', "minecraft:polished_deepslate"),
        Map.entry('B', "minecraft:cyan_concrete"),
        Map.entry('C', "minecraft:blue_concrete_powder"));

    /** From the top down, west to east; dots are air. */
    static final String[] ROWS = {
        ".............................................................ll.............................................................",
        ".............................................................iil............................................................",
        "............................................................lyyl............................................................",
        "...........................................................lnaynl...........................................................",
        "...........................................................lfadfl...........................................................",
        ".....................................................ll...liafddil....l.....................................................",
        "...................................................loyil..oayaddbn..loaAol..................................................",
        ".....................ll...........................lfaayil.mgbadddl.nyaaaazl........................ll......lll..............",
        "...............lml...lvl........l................Aaaayddl.nbbadrdllfyaaybyml................ll...lnttl....lxvxl.............",
        "...............zaill.llll......lBn........nll...lBeddbrrlAmbdydrrmymddydrdel....li........lnyn...ltrsrlnnlxvxll.............",
        "...............iBlvllrttnlol...lydn.......ignl..lmdddbrriyyddyrrdfbndddrrrdl...ndf.......lBggl...lstsnnttnxlll....n.........",
        "...............llxxvlsCsnxvl...lfgdl.....lmbdnlnzimdddrrmddbdbrdbrdnrddrrrmznlnddBl.....ndbbdl...llrnlnsrulvl.....m.........",
        "........lnnll..lnllxlsssnxlnol.lgbddl..lfymdrrnaaaznrrrnmdrddbddrrdlrrdrrAaaaorrmfyzllnlddbddl..lvvllvlssrlll.lim..l........",
        ".......laaaailnfaazlxlnnnozaayiimdbdroiyaaymiyaaybyfmrnffrrrdddrrrrllnnlmybbbazfaayayyazrddrmiimoxxxxxllnfffffyaaziAl.......",
        "......lyaaaaylyaaaaflolzaaaaaaaaynmnliiiiebbiiiAmddbAlmyfllnnmllllllzyyyilmmddfiimmmiiiilnnlyaaaolllllloyaaaaaaaaaaafll.....",
        "......laayfilliafifmlllyBBfaayyyBmmnllmmmmbnlnmmmnmlyyyaaaaaayimlllmiyafimmmmmlnmmmmmmmmmmnzffafmmmmmmmafffBfaayyfBayyl.....",
        "......lyfBmBBmnymBmBdllBBBmfymmmrBBmlldBdndllmBBBmllyaafyaffyadBnlndBiBmBrrrdBlmBrrrrrrrrrmnmmymrBBBBBBBmmmrmiadBmmmlfl.....",
        "......lilBBdBBlfmBdddllmdddBiddddddmlldddmdllmdddBllmfmmmimmmfmdnlnddBBdddddddlmddmmddmmddBlBdBddddddddBmdddddydBdddlAl.....",
        "....lllllBdddBlnmddddllmddddBBBBBBBmlldddmdllBddddllBBdddBBBBaBBmlndddddddddddlmddmnddmmddBlBddddBBBBBBmlBBBddfddBBBlllll...",
        "...lfflllddddBllmddddllmddddmnnnnnnllldddmAllBddddllBddddnnnnmnnllmddddmndddddlmddddmmddddBlBddddnnnnnnllnnnddBddnnnllifm...",
        "..lfaayllddddBllmddddllmddddmnnnnnnlllddddmllBddddllBddddnnnnnnnllmdddddBdddddlidddmnnmddddlBddddBBBBBBmlnnndddddnnnllyayl..",
        ".lfaayyildddddllmddddllmddddmnnnnnnlllddddillBddddllBddddnnnnnnnllmdddddddddddlBdddmmmmddddldddddddddddmlnnndddddnnnllfyafl.",
        "llmffniildddddllmdddelliddddmnnnnnnllledddBllBdeeellBddddmnnnnnnllmeddddddddddlBeddiddiddddldeeddddddddmlnnndddddnnllllifmAl",
        "lvxlnlllldeeddllmddeellieeddmllllllllleeedBllBeeeelldeeedlllllllllmeeedddddddilBedddddddeedldeeedddddddmlllldeeeellnssllnlxl",
        "llxvxxxlleeeedllmeeeenlieeeemllllllllleeeeBlldeeeelldeeeelllllllllmeeeeBAddeddlBeeeeeeeeeeeldeeeeAmmmmmnlllleeeeelltssplxxll",
        "..llxollleeeedllieeeenlBeeeemllllllllleeeeBnndeeeelleeeeemllllllllmeeeeindeeeelBeeeedBeeeeeleeeeennnnnnllllleeeeellsssslxll.",
        "..lllnsrleeeeeeeeeeeenlBeeeeeeeeeeedlleeeeeeeeeeeelleeeeeeeeeeeeilmeeeeineeeeelBeeeemneeeeeleeeeennnnnnllllleeeeelllsslll...",
        "..lllstsleeeeeeeeeeeenlBeeeeeeeeeeedlleeeeeeeeeeeelleeeeeeeeeeeeilmeeeeBneeeeelBeeeemneeeeeleeeeennnnnnllllleeeeelxxllxll...",
        "..oxltnsnnmeeeeeeeeinllBeeeeeeeeeeeelleeeeeeeeeeeelleeeeeeeeeeeeilmeeeeBleeeeelBeeeemneeeeeleeeeellllllllllleeeeeloxxlllol..",
        "..lllstsllneeeeeeeeAnllmiiiiiiiiiiimlliiiiiiiiiiiillmiiiiiiiiiiinlliiiinlmiiiilmiiiinliiiimlmiiiilllllllllllAiiiilxlll.lym..",
        "....llrnlllllllllllnnlllnnnnnnnnnnnlllnnnnnnnnnnnnlllnnnnnnnnnnnlllnnnnlllnnnnllnnnnllnnnnlllnnnnllllllxllllnnnnnllxll..ll..",
        ".....lxlxllnnnnnnnnnnlllnnnnnnnnnnnlllnnnnnnnnnnnnlllnnnnnnnnnnnlllnnnnlllnnnnllnnnnllnnnnlllnnnnloxolxxxlllnnnnnlllxl......",
        ".....llvlllnnnnnnnnlllllnnnnnnnnnnnlllnnnnnnnnnnnnlllnnnnnnnnnnnlllnnnnlllnnnnllnnnnllnnnnnllnnnnlxxlrnlxollnnnnnl.lll......",
        "......llllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllsttrllllllllll..........",
        "........lllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllllxxltnssllllllllll..........",
        "...........lmbybdrdbddl..lmdbdmrrnnnlfybbdmllmrnrdrrnrnddyaabbdddllrbdddllndddbyybdrmdrll..lddmlllxlptsnfydedbdl............",
        "............lnfbdllddl.....loxxxll..lmbbdl.....lmddrl.llrdyaybbdnl.lfill..lmdrmbydrllll.....loll.lxxllllfbllldl.............",
        "..............Bdl..im.......lxxll....lmbnl......lddl....lnebyddml...Am.....llllibdl..........l..lxol....fdl.................",
        "..............mdl..mm.......llxl......mbl........nB.......nbyddl....ll.........lbn..............lll.....Bml.................",
        "..............lm.............ll.......ldl........lm.......ldydml...............ldl......................mm..................",
        ".......................................m...................lfdl.................ml......................ll..................",
        "...........................................................lfdl.............................................................",
        "............................................................mdl.............................................................",
        "............................................................ll.............................................................."
    };

    private HubLogo() {
    }
}
