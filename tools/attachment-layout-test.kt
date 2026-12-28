package com.example.websitetopk
import kotlin.math.abs

/** Standalone JVM regression checks: compile together with AttachmentLayout.kt and run this main. */
fun main() {
    val a=AttachmentLayout
    val images=listOf(AttachmentLayout.Size(100,200),AttachmentLayout.Size(80,100),AttachmentLayout.Size(120,50))
    val v=a.plan(images,AttachmentLayout.Direction.VERTICAL,1000,1_000_000)
    check(v.width==120&&v.height==440)
    check(v.placements.map{it.top}==listOf(0,240,390))
    check(v.placements.all{it.left==0&&it.width==v.width})
    check(v.placements.zip(images).all{(spot,source)->abs(spot.height.toDouble()/spot.width-source.height.toDouble()/source.width)<.01})
    val pdfs=a.verticalSheets(listOf(images.take(2),images.drop(2)),2400,4_000_000)
    check(pdfs.map{it.width}.distinct().size==1)
    check(pdfs.flatMap{it.placements}.zip(images).all{(spot,source)->abs(spot.height.toDouble()/spot.width-source.height.toDouble()/source.width)<.01})
    val mixed=a.verticalSheets(listOf(listOf(AttachmentLayout.Size(600,800),AttachmentLayout.Size(1200,800)),listOf(AttachmentLayout.Size(300,1800))),2400,4_000_000)
    check(mixed.map{it.width}.distinct().size==1&&mixed.all{it.height<=2400&&it.width.toLong()*it.height<=4_000_000})
    check(mixed.flatMap{it.placements}.all{it.width==mixed[0].width})
    val h=a.plan(images,AttachmentLayout.Direction.HORIZONTAL,1000,1_000_000)
    check(h.width==300&&h.height==200)
    check(h.placements.map{it.left}==listOf(0,100,180))
    check(h.placements.map{it.top}==listOf(0,50,75))
    val big=a.plan(List(10){AttachmentLayout.Size(1080,2400)},AttachmentLayout.Direction.VERTICAL,16000,12_000_000)
    check(big.width<=16000&&big.height<=16000&&big.width.toLong()*big.height<=12_000_000)
    check(big.placements.size==10)
    check(abs(big.placements.first().width.toDouble()/big.placements.first().height-1080.0/2400.0)<0.002)
    check(a.append(listOf("a","b"),listOf("b","c","a","d"),4)==listOf("a","b","c","d"))
    check(a.move(listOf("a","b","c"),1,-1)==listOf("b","a","c"))
    check(a.move(listOf("a","b","c"),2,1)==listOf("a","b","c"))
    check(runCatching{a.append(listOf("a"),listOf("b","c"),2)}.isFailure)
    check(runCatching{a.plan(emptyList(),AttachmentLayout.Direction.VERTICAL,1000,1000000)}.isFailure)
    check(runCatching{a.plan(listOf(AttachmentLayout.Size(0,100)),AttachmentLayout.Direction.HORIZONTAL,1000,1000000)}.isFailure)
    println("Attachment layout and selection tests passed")
}
