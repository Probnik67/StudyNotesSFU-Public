package ru.studynotes.sfu.ai.plan

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OcrLayoutTest {
    private fun join(left: String, right: String, kind: String) =
        JSONObject().put("left",left).put("right",right).put("kind",kind)

    private fun format(text: String, vararg entries: JSONObject): OcrLayout.Formatted =
        OcrLayout.format(text, OcrLayout.parseJoins(text, JSONArray(entries.toList())).orEmpty())

    @Test fun physicalWrappingPreservesParagraphsAndRealHyphens() {
        val page = "4.3. Микрометоды — это методы\nанализа при которых используется\n0,01 мл.\n   раствора\n\nПрост-\nранство и физико-\nхимический анализ.\n4.4. Новый пункт"
        val output = format(page, join("это методы","анализа при","space"),
            join("используется","0,01 мл.","space"), join("0,01 мл.","раствора","space"),
            join("Прост-","ранство","word"), join("физико-","химический","hyphen"),
            join("анализ.","4.4. Новый","space"))
        assertEquals("4.3. Микрометоды — это методы анализа при которых используется 0,01 мл. раствора\n\nПространство и физико-химический анализ.\n4.4. Новый пункт",output.text)
        assertEquals(5,output.joins)
        assertEquals(2,output.words)
        assertEquals(0,output.formulas)
    }

    @Test fun formulasContinueOnEitherSideOfAnOperatorWithoutChangingIt() {
        for (op in listOf("+","-","−","*","/","=","×","÷")) {
            val end = "x $op\n  2"
            val start = "x\n  $op 2"
            assertEquals("x $op 2",format(end,join("x $op","2","formula")).text)
            assertEquals("x $op 2",format(start,join("x","$op 2","formula")).text)
            assertEquals(1,format(end,join("x $op","2","formula")).formulas)
        }
        val calculation = "E = hν\n= 2,1 эВ\n\nCu(OH)₂ +\n4NH₃ → [Cu(NH₃)₄](OH)₂"
        assertEquals("E = hν\n= 2,1 эВ\n\nCu(OH)₂ + 4NH₃ → [Cu(NH₃)₄](OH)₂",
            format(calculation,join("Cu(OH)₂ +","4NH₃","formula")).text)
        val duplicateOrUnary = "x -\n- y"
        assertEquals(duplicateOrUnary,format(duplicateOrUnary,join("x -","- y","formula")).text)
    }

    @Test fun protectedStructuresAndInvalidJoinsRemainExactlyAsRead() {
        val page = "Первый абзац\n\nВторой абзац\nE = hν\nСледующий текст\nCH₃-C=NO  \\   / ON=C-CH₃\n     |         Ni\nНовый пункт\n2. Другая формула"
        val output = format(page,join("Первый абзац","Второй абзац","space"),
            join("Второй абзац","E = hν","space"),join("E = hν","Следующий текст","space"),
            join("ON=C-CH₃","|         Ni","formula"),join("Новый пункт","2. Другая","space"),
            join("несуществующий фрагмент","E = hν","space"))
        assertEquals(page,output.text)
        assertEquals(0,output.joins)
        val unknown = "сло[неразборчиво]-\nво"
        assertEquals(unknown,format(unknown,join("неразборчиво]-","во","word")).text)
        val ambiguous = "да\nнет\nда\nнет"
        assertEquals(ambiguous,format(ambiguous,join("да","нет","space")).text)
        val conflict = "физико-\nхимический"
        assertEquals(conflict,format(conflict,join("физико-","химический","word"),join("физико-","химический","hyphen")).text)
        val ordinary = "x +\ny"
        assertEquals(ordinary,format(ordinary,join("x +","y","space")).text)
    }

    @Test fun primaryEnvelopeAndOldPlainResponsesAreSafe() {
        val page = "прост-\nранства"
        val payload = JSONObject().put("text",page).put("joins",JSONArray().put(join("прост-","ранства","word"))).toString()
        val reading = OcrLayout.readPrimary(payload)!!
        assertEquals(page,reading.text)
        assertEquals("пространства",OcrLayout.format(reading.text,reading.joins).text)
        assertEquals(OcrLayout.Reading(page),OcrLayout.readPrimary(page))
        assertEquals(reading,OcrLayout.readPrimary("```json\n$payload\n```"))
        assertNull(OcrLayout.readPrimary("{\"text\": \"неполный"))
        assertNull(OcrLayout.readPrimary("{\"joins\":[]}"))
        assertNull(OcrLayout.readPrimary("{\"text\": \"\"}"))
        assertEquals(OcrLayout.Reading(page),OcrLayout.readPrimary(JSONObject().put("text",page).put("joins","bad").toString()))
    }

    @Test fun reviewUsesCorrectedLiteralAnchorsAndCanExplicitlyKeepEveryLine() {
        val page = "неверно прост-\nранства"
        val answer = JSONObject().put("edits",JSONArray().put(JSONObject()
            .put("line",1).put("old","неверно").put("new","верно").put("basis","photo")))
            .put("joins",JSONArray().put(join("верно прост-","ранства","word")))
        val review = PlanProtocol.applyFullReview(page,answer.toString())!!
        assertEquals("верно прост-\nранства",review.text)
        assertEquals("верно пространства",OcrLayout.format(review.text,review.layoutJoins!!).text)
        assertEquals(emptyList<OcrLayout.Join>(),PlanProtocol.applyFullReview(page,"""{"edits":[],"joins":[]}""")!!.layoutJoins)
        assertNull(PlanProtocol.applyFullReview(page,"""{"edits":[]}""")!!.layoutJoins)
        // The text edit is still accepted if layout metadata is unusable.
        assertEquals("верно прост-\nранства", PlanProtocol.applyFullReview(page, answer.put("joins","bad").toString())!!.text)
    }
    private fun repeated(left: String, right: String, basis: String = "visual_wrap") =
        join(left,right,"formula_repeat").put("basis",basis)

    @Test fun repeatedOperatorRequiresFullPhotoConfirmationAndKeepsOneExactSign() {
        val page = "2x²+5x-\n-3x+7=0"
        val proposals = OcrLayout.parseJoins(page,JSONArray().put(repeated("2x²+5x-","-3x+7=0")))!!
        assertEquals(page,OcrLayout.format(page,proposals).text)
        val audit = PlanProtocol.applyFullReview(page,JSONObject().put("edits",JSONArray())
            .put("joins",JSONArray().put(repeated("2x²+5x-","-3x+7=0"))).toString())!!
        val result = OcrLayout.format(audit.text,audit.layoutJoins!!,allowRepeatedOperators=true)
        assertEquals("2x²+5x-3x+7=0",result.text)
        assertEquals(1,result.formulas)
        assertEquals(1,result.repeatedOperators)
        val spaced = "x² + 2x +\n+ 3 = 0"
        val spacedResult = OcrLayout.format(spaced,OcrLayout.parseJoins(spaced,JSONArray()
            .put(repeated("x² + 2x +","+ 3 = 0")))!!,allowRepeatedOperators=true)
        assertEquals("x² + 2x + 3 = 0",spacedResult.text)
        for (op in listOf("*","/","=","×","÷","−")) {
            val left = "2x+5x$op"
            val right = "${op}3"
            val source = "$left\n$right"
            val joins = OcrLayout.parseJoins(source,JSONArray().put(repeated(left,right)))!!
            assertEquals("${left}3", OcrLayout.format(source,joins,allowRepeatedOperators=true).text)
        }
    }

    @Test fun ambiguousOrDifferentOperatorsAreNotRemoved() {
        val pairs = listOf("x-" to "-y","a+2-" to "-(-b)","2x-" to "+3x",
            "x = 2 =" to "= 4","2x++" to "+3=0","2x+" to "+-3=0",
            "первое слово -" to "- второе слово", "2x + |" to "| + 2")
        for ((left,right) in pairs) {
            val page = "$left\n$right"
            val proposals = OcrLayout.parseJoins(page,JSONArray().put(repeated(left,right)))!!
            val result = OcrLayout.format(page,proposals,allowRepeatedOperators=true)
            assertEquals(page,result.text)
            assertEquals(0,result.repeatedOperators)
        }
        val page = "2x²+5x-\n-3x+7=0"
        assertEquals(page,OcrLayout.format(page,OcrLayout.parseJoins(page,JSONArray()
            .put(repeated("2x²+5x-","-3x+7=0","science")))!!,allowRepeatedOperators=true).text)
        assertEquals(page,OcrLayout.format(page,OcrLayout.parseJoins(page,JSONArray()
            .put(join("2x²+5x-","-3x+7=0","formula_repeat")))!!,allowRepeatedOperators=true).text)
    }

}
