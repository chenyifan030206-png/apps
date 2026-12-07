package studio.qingying.raw

import org.json.JSONObject

internal data class Preset(val id: String, val name: String, val category: String, val edit: Edits) {
    fun json() = JSONObject().put("id",id).put("name",name).put("category",category).put("edit",edit.json())
    companion object {
        fun read(json: JSONObject) = Preset(json.getString("id"),json.getString("name").take(70),
            json.getString("category").take(30),Edits.read(json.getJSONObject("edit").toString()))
    }
}

internal object Presets {
    private data class Recipe(
        val name:String,val ev:Float,val warm:Float,val contrast:Float,val chroma:Float,val toe:Float,
        val mid:Float,val shadowHue:Int,val shadowChroma:Float,val lightHue:Int,val lightChroma:Float,
        val grain:Float = 0f,val detail:Float = 0f,val vignette:Float = 0f,
        val mix:Map<Int,Float> = emptyMap()
    )

    private fun create(category:String, categoryId:String, entries:List<Recipe>, monochrome:Boolean=false):List<Preset> =
        entries.mapIndexed { index,r ->
            var p=Pros().set(Control.Vibrance,r.chroma).set(Control.Grain,r.grain)
                .set(Control.Texture,r.detail).set(Control.Vignette,r.vignette)
            val curve=mapOf(0 to listOf(CurvePoint(0f,r.toe),CurvePoint(.5f,r.mid),CurvePoint(1f,1f)))
            p=if(monochrome) p.set(Control.Mono,1f).copy(curves=curve,mono=r.mix)
            else p.copy(curves=curve,hsl=r.mix,wheels=mapOf(0 to r.shadowHue.toFloat(),1 to r.shadowChroma,
                6 to r.lightHue.toFloat(),7 to r.lightChroma).filterValues { it!=0f })
            Preset("$categoryId-${index+1}",r.name,category,Edits(ev=r.ev,warmth=r.warm,contrast=r.contrast,pro=p))
        }

    val builtIn:List<Preset> = buildList {
        addAll(create("自然色彩","nature",listOf(
            Recipe("日光本色",.03f,.03f,.04f,.09f,.01f,.51f,220,.025f,48,.025f),
            Recipe("薄云",.17f,-.07f,-.15f,.06f,.027f,.54f,214,.06f,40,.015f),
            Recipe("暖窗",.10f,.23f,-.08f,-.08f,.015f,.53f,195,.035f,55,.08f),
            Recipe("清晨蓝",-.06f,-.17f,.08f,.14f,.008f,.49f,225,.10f,54,.02f),
            Recipe("平衡色",0f,.01f,-.06f,.035f,0f,.505f,230,0f,50,0f,detail=.04f),
            Recipe("暮色",-.14f,.11f,.17f,-.07f,.025f,.47f,252,.09f,38,.11f))))
        addAll(create("人像","portrait",listOf(
            Recipe("窗边肖像",.17f,.06f,-.12f,-.05f,.015f,.55f,221,.04f,48,.03f,detail=-.11f),
            Recipe("柔杏",.08f,.23f,-.18f,-.14f,.033f,.55f,215,.05f,45,.10f,detail=-.17f),
            Recipe("略冷影棚",.03f,-.14f,.09f,-.09f,.012f,.52f,228,.07f,46,.04f),
            Recipe("粉色晨光",.20f,.12f,-.17f,.02f,.045f,.56f,300,.07f,39,.08f,mix=mapOf(1 to -.12f)),
            Recipe("胶片肖像",.04f,.05f,-.07f,-.12f,.049f,.52f,219,.05f,49,.07f,.22f),
            Recipe("剪影边光",-.10f,.15f,.16f,.08f,.011f,.46f,250,.12f,38,.14f,vignette=-.23f),
            Recipe("素白",.25f,-.04f,-.20f,-.2f,.038f,.57f,205,.02f,48,.02f),
            Recipe("暖棕",-.07f,.25f,.13f,-.09f,.023f,.48f,45,.08f,51,.12f,.14f))))
        addAll(create("胶片","film",listOf(
            Recipe("暖调负片",.07f,.15f,-.04f,-.14f,.044f,.53f,163,.08f,53,.12f,.23f),
            Recipe("冷调反转",-.12f,-.23f,.23f,.19f,.014f,.48f,223,.13f,58,.08f,.14f),
            Recipe("青绿负片",.08f,-.06f,-.05f,-.08f,.066f,.55f,159,.13f,49,.06f,.28f,mix=mapOf(10 to .25f)),
            Recipe("奶油日晒",.19f,.30f,-.22f,-.23f,.077f,.57f,216,.05f,48,.15f,.19f),
            Recipe("褪色蓝调",.03f,-.13f,-.13f,-.23f,.096f,.52f,232,.14f,53,.05f,.31f),
            Recipe("红调暗房",-.10f,.11f,.15f,.09f,.029f,.48f,288,.07f,28,.16f,.23f,mix=mapOf(1 to .21f)),
            Recipe("钨丝灯卷",-.03f,-.07f,.09f,-.035f,.032f,.49f,231,.17f,28,.16f,.25f),
            Recipe("粗粒纪实",-.07f,-.03f,.17f,-.15f,.045f,.49f,208,.05f,52,.07f,.46f,detail=.17f),
            Recipe("柔绿正片",.04f,.05f,.10f,.11f,.032f,.51f,145,.11f,60,.05f,.12f),
            Recipe("琥珀药浴",-.09f,.34f,.13f,-.22f,.067f,.47f,46,.09f,45,.21f,.34f))))
        addAll(create("电影","cinema",listOf(
            Recipe("青橙",-.08f,.06f,.17f,.08f,.029f,.49f,209,.24f,49,.22f,.11f),
            Recipe("蓝色电影",-.27f,-.21f,.12f,-.13f,.023f,.43f,235,.22f,209,.08f,.17f),
            Recipe("暮色紫调",-.19f,-.04f,.12f,-.12f,.058f,.46f,287,.19f,341,.09f),
            Recipe("暖黄公路",.02f,.21f,.21f,-.04f,.027f,.51f,193,.09f,42,.24f,.13f),
            Recipe("雨天街灯",-.15f,-.12f,.08f,-.14f,.027f,.47f,218,.19f,26,.18f,.14f),
            Recipe("低反差电影",.04f,.02f,-.19f,-.20f,.083f,.52f,194,.10f,49,.08f,.12f),
            Recipe("黑场暖色",-.23f,.15f,.27f,-.13f,.015f,.44f,191,.10f,44,.23f,vignette=-.4f),
            Recipe("绿影",-.16f,-.02f,.24f,-.08f,.025f,.47f,155,.22f,67,.11f),
            Recipe("深红钠灯",-.21f,.20f,.23f,.04f,.039f,.47f,277,.15f,27,.21f,.18f),
            Recipe("冷白对白",.13f,-.16f,.13f,-.18f,.015f,.53f,219,.13f,54,.025f,.09f))))
        addAll(create("风光","landscape",listOf(
            Recipe("山间空气",.04f,-.06f,.12f,.17f,.014f,.52f,219,.06f,58,.04f,detail=.24f),
            Recipe("暖金峡谷",-.03f,.24f,.17f,.14f,.008f,.49f,219,.11f,50,.14f),
            Recipe("森林蕨绿",-.08f,-.06f,.13f,.12f,.018f,.48f,165,.15f,69,.07f,mix=mapOf(10 to .34f)),
            Recipe("湖岸微蓝",.09f,-.16f,.03f,.17f,.018f,.54f,214,.10f,55,.025f),
            Recipe("雪地清冽",.15f,-.13f,.04f,-.08f,.004f,.55f,218,.12f,56,.01f),
            Recipe("海风",.11f,-.04f,.09f,.25f,.019f,.53f,205,.08f,66,.035f,mix=mapOf(13 to .25f,16 to .14f)),
            Recipe("逆光旷野",.04f,.14f,-.12f,.15f,.036f,.54f,220,.13f,48,.11f),
            Recipe("阴郁松林",-.17f,-.03f,.18f,-.13f,.027f,.46f,171,.14f,54,.045f,detail=.22f,vignette=-.18f))))
        addAll(create("城市街拍","street",listOf(
            Recipe("街头纪实",-.01f,-.05f,.15f,-.04f,.026f,.50f,220,.075f,53,.05f,.24f,detail=.22f),
            Recipe("午后砖墙",.02f,.20f,.13f,.11f,.024f,.52f,220,.065f,37,.12f,.1f,mix=mapOf(4 to .14f)),
            Recipe("极简建筑",.10f,-.09f,.12f,-.18f,.017f,.54f,224,.05f,56,.01f,detail=.30f),
            Recipe("霓虹路口",-.10f,-.13f,.17f,.22f,.03f,.49f,263,.16f,38,.14f,mix=mapOf(22 to .2f)),
            Recipe("阴天东京",.03f,-.09f,-.13f,-.15f,.056f,.54f,181,.10f,49,.06f,.19f),
            Recipe("街角逆光",.09f,.08f,.05f,-.05f,.045f,.56f,236,.09f,44,.13f,.14f))))
        addAll(create("夜景","night",listOf(
            Recipe("蓝时",-.07f,-.17f,.12f,.12f,.013f,.49f,227,.18f,50,.08f),
            Recipe("钨灯小巷",.09f,-.11f,.13f,-.10f,.017f,.52f,219,.19f,43,.08f),
            Recipe("雨夜紫光",-.13f,-.12f,.13f,.06f,.038f,.48f,274,.21f,322,.10f),
            Recipe("暖窗灯",.03f,.17f,.08f,-.13f,.035f,.53f,209,.13f,44,.14f),
            Recipe("凌晨街口",.14f,-.05f,-.11f,-.12f,.025f,.56f,200,.11f,58,.04f),
            Recipe("夜城深黑",-.22f,.01f,.24f,.08f,.008f,.45f,235,.13f,41,.12f,vignette=-.24f))))
        addAll(create("黑白","mono",listOf(
            Recipe("银盐街头",-.04f,0f,.21f,0f,.018f,.50f,0,0f,0,0f,.34f,mix=mapOf(1 to .32f,5 to -.35f)),
            Recipe("红滤镜山谷",.04f,0f,.20f,0f,.012f,.51f,0,0f,0,0f,.12f,mix=mapOf(0 to .5f,5 to -.68f,6 to -.37f)),
            Recipe("柔灰肖像",.13f,0f,-.19f,0f,.05f,.54f,0,0f,0,0f,.12f,mix=mapOf(1 to .56f,2 to .22f)),
            Recipe("黄滤镜旅拍",.03f,0f,.14f,0f,.022f,.52f,0,0f,0,0f,.21f,mix=mapOf(2 to .56f,4 to -.37f,5 to -.18f)),
            Recipe("高反硬调",-.19f,0f,.35f,0f,.008f,.44f,0,0f,0,0f,.28f,detail=.25f),
            Recipe("雾面纸基",.09f,0f,-.24f,0f,.081f,.57f,0,0f,0,0f,.20f,mix=mapOf(0 to .23f,5 to .24f))),true))
    }

    fun apply(current:Edits, preset:Preset, amount:Float, light:Boolean, color:Boolean, effects:Boolean):Edits {
        if(amount==0f) return current
        val v=preset.edit
        fun blend(a:Float,b:Float)=a+(b-a)*amount
        var p=current.pro
        for(c in Control.entries) {
            if(c.name !in v.pro.values) continue
            val enabled=when(c.ordinal) {
                in 0..6 -> light
                in 7..13, in 46..54 -> color
                else -> effects
            }
            if(enabled) p=p.set(c,blend(p[c],v.pro[c]))
        }
        if(light) p=p.copy(curves=v.pro.curves.mapValues { (_,list) -> list.map { CurvePoint(it.x,blend(it.x,it.y).coerceIn(0f,1f)) } })
        if(color) p=p.copy(lut=v.pro.lut,lutAmount=(v.pro.lutAmount*amount).coerceIn(0f,1f),hsl=v.pro.hsl.mapValues { (_,f) -> (f*amount).coerceIn(-1f,1f) },
            wheels=v.pro.wheels.mapValues { (i,f) -> if(i%3==0) f else (f*amount).coerceIn(-1f,1f) },
            mono=v.pro.mono.mapValues { (_,f) -> (f*amount).coerceIn(-1f,1f) })
        return current.copy(
            ev=if(light) blend(current.ev,v.ev).coerceIn(-5f,5f) else current.ev,
            contrast=if(light) blend(current.contrast,v.contrast).coerceIn(-1f,1f) else current.contrast,
            shadows=if(light) blend(current.shadows,v.shadows).coerceIn(-1f,1f) else current.shadows,
            highlights=if(light) blend(current.highlights,v.highlights).coerceIn(-1f,1f) else current.highlights,
            warmth=if(color) blend(current.warmth,v.warmth).coerceIn(-1f,1f) else current.warmth,
            tint=if(color) blend(current.tint,v.tint).coerceIn(-1f,1f) else current.tint,pro=p)
    }
}
