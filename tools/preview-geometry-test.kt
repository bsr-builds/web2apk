package com.example.websitetopk
import kotlin.math.abs
fun main(){
    val portrait=PreviewGeometry.fit(1080,1800,2400.0/1080)
    check(portrait.width==810&&portrait.height==1800)
    val zoom=PreviewGeometry.fit(1080,1800,2400.0/1080,2.0)
    check(zoom.width==1080&&zoom.height==2400)
    val landscape=PreviewGeometry.fit(1080,1800,9.0/16)
    check(landscape.width==1080&&landscape.height==608)
    val tall=PreviewGeometry.fit(1080,1800,10000.0/1080,3.0)
    check(tall.width<=1080&&tall.height>1800&&abs(tall.height.toDouble()/tall.width-10000.0/1080)<0.03)
    val out=PreviewGeometry.fit(1080,1800,2400.0/1080,.5)
    check(out.width==405&&out.height==900)
    val bounded=PreviewGeometry.fit(1080,1800,100.0,20.0)
    check(bounded.width<=1080&&bounded.height<=16000)
    println("Preview geometry: 6 tests passed")
}
