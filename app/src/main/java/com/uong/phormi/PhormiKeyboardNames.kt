package com.uong.phormi

import java.util.Locale

/**
 * Common Nigerian and West African first names that the general word list does not know.
 *
 * A name that is one key-slip away from a common English word must never be autocorrected:
 * "femi"→"semi", "dayo"→"day", "ayo"→"ago", "ola"/"olu"→"old", "sade"→"same", "toke"→"tone",
 * "ugo"→"ago", "ike"→"like", "chima"→"china", "bello"→"hello", "musa"→"must". Gboard learns this
 * from the contact book; without that permission a bundled list is the equivalent. Names are also
 * offered as suggestions while typing ("fem" → "Femi").
 *
 * Lower-case letters only. Add names here, one per comma; the list is consulted by [isName] before
 * any automatic correction and never overrides a correction the user has accepted by tapping.
 */
object PhormiKeyboardNames {
    private val names: Set<String> = """
        ada, adaeze, adanna, ade, adebayo, adedamola, adekunle, adeola,
        aderemi, adesanya, adesewa, adetola, adetoun, adewale, adewunmi, adeyemi,
        adjei, adjoa, adwoa, afia, afolabi, ahmad, ahmed, aisha,
        aishat, akosua, akua, ali, amadi, amaka, amanam, amara,
        amarachi, amina, aminat, amma, aniedi, aniekeme, antwi, appiah,
        asamoah, asante, asuquo, atiku, atta, ayinde, ayo, ayobami,
        ayodeji, ayodele, baaba, babajide, babatunde, banji, bassey, bediako,
        bello, bilikisu, bimbo, binta, boateng, bola, buhari, bunmi,
        chidera, chidi, chidiebere, chidinma, chike, chima, chimaobi, chinaza,
        chinedu, chinelo, chinonso, chinonye, chinwe, chisom, chizoba, chukwu,
        chukwudi, chukwuemeka, dami, damilola, dammy, dapo, darko, dayo,
        ebele, ebuka, ebun, efemena, efosa, ekene, ekow, ekpenyong,
        emeka, emem, eniola, enitan, enyinna, ese, esosa, essien,
        etienam, etim, etinosa, ewurama, eyram, eze, fatima, fejiro,
        femi, fiifi, fola, folake, folashade, foluso, funke, funmi,
        funmilayo, garba, gbenga, hadiza, halima, hauwa, ibironke, ibrahim,
        idara, idiat, idorenyin, idowu, ifeanyi, ifeoma, ifunanya, ijeoma,
        ike, ikechukwu, ikem, ikenna, imabong, inemesit, iniobong, isah,
        ita, iyabo, jojo, kabir, kabirat, kaeto, kamto, kanayo,
        kehinde, kemi, kemisola, khadija, khadijat, kofi, kojo, kola,
        kolawole, kudirat, kwabena, kwame, kweku, kwesi, lanre, lawal,
        lekan, lola, maame, mansa, maryam, mayowa, mfon, moji,
        mojisola, morufat, muritala, musa, mustapha, mutiat, nafisat, nana,
        ndifreke, ngozi, nii, nimota, nkechi, nkiruka, nnamdi, nnenna,
        nsikak, nsikan, nwamaka, obi, obianuju, obinna, obioma, obiora,
        ogaga, ogechi, oghenero, oghenetega, okechukwu, okezie, okon, ola,
        olamide, olatunji, olu, oluchi, olumide, oluwaseun, oluwatosin, omatsola,
        omolade, omolara, onome, onyeka, onyekachi, onyinye, opoku, oreva,
        orode, osaro, osaze, osei, ovie, owusu, rabiat, rabiu,
        rasheedat, remi, ronke, sade, sadiq, salamat, salihu, sani,
        sanusi, segun, sekinat, selorm, sena, seun, seyi, shehu,
        sherifat, shola, simi, sola, somto, subomi, suleiman, taiwo,
        tayo, tega, temi, timi, titilayo, tobe, tobi, tochi,
        tochukwu, toke, tola, tolani, tomi, tope, tosin, toyin,
        tukur, tunde, ubong, uche, uchechukwu, udeme, udoka, uduak,
        ufoma, ugo, ugochukwu, ugonna, uloma, umar, umeh, unoma,
        usman, uwem, uwemedimo, uzo, uzoma, wale, wuraola, yaa,
        yakubu, yaw, yemi, yetunde, yewande, yinka, yusuf, zainab
    """.trimIndent().split(',').map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()

    fun isName(word: String): Boolean = word.lowercase(Locale.ROOT) in names

    /** Names starting with [prefix], alphabetically, for the suggestion strip. */
    fun startingWith(prefix: String, limit: Int = 2): List<String> {
        val p = prefix.trim().lowercase(Locale.ROOT)
        if (p.isEmpty()) return emptyList()
        return names.asSequence().filter { it != p && it.startsWith(p) }.sorted().take(limit).toList()
    }

    internal fun all(): Set<String> = names
}
