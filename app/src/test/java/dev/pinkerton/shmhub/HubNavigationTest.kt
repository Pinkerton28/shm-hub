package dev.pinkerton.shmhub

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class HubNavigationTest {
    @Test fun flagRequiresExplicitPanelSetting() {
        assertTrue(swaggerEnabled("""window.__APP_CONFIG__ = {
          VITE_SHOW_SWAGGER: "true",
        };"""))
        assertTrue(swaggerEnabled("""window.__APP_CONFIG__={"VITE_SHOW_SWAGGER":"true"};"""))
        for (invalid in listOf("", "true", "<html>Swagger</html>",
            """window.__APP_CONFIG__={VITE_SHOW_SWAGGER:"false"};""",
            """window.__APP_CONFIG__={VITE_SHOW_SWAGGER:true};""",
            """window.__APP_CONFIG__={VITE_SHOW_SWAGGER:"true",VITE_SHOW_SWAGGER:"false"};"""))
            assertFalse(swaggerEnabled(invalid))
    }

    @Test fun resourcesUseThePanelRoot() {
        val admin=serverAddress("https://panel.example.org:8443")
        assertEquals(admin.origin()+"/config.js",endpointUrl(admin,Endpoint.PANEL_CONFIG))
        assertEquals(admin.origin()+"/version.json",endpointUrl(admin,Endpoint.PANEL_VERSION))
        assertEquals(admin.origin()+"/shm/v1/swagger_admin.json",endpointUrl(admin,Endpoint.ADMIN_DOCS))
        assertEquals(admin.origin()+"/shm/v1/swagger.json",endpointUrl(admin,Endpoint.CLIENT_DOCS))
    }

    @Test fun documentSearchAndCommonParameters() {
        val docs=parseReference(JSONObject("""{"paths":{"/sample":{
          "parameters":[{"name":"id"}],"get":{"summary":"Профиль","tags":["Клиенты"]},"post":{}
        }},"components":{"schemas":{}}}"""))
        assertEquals(2,docs.methods.size)
        assertEquals("GET",docs.filter("клиент").single().method)
        assertTrue(docs.filter("ПРОФИЛЬ").single().details.has("pathParameters"))
        assertEquals(2,docs.filter("/sample").size)
        assertEquals(1,docs.filter("post").size)
        assertThrows(ConnectionIssue.Failure::class.java) { parseReference(JSONObject()) }
    }

    @Test fun closingProfilesPreservesUnrelatedContext() {
        val path="$homePage|$profilesPage|user:12|user:12>$servicesPage|user:123"
        assertEquals("$homePage|$profilesPage|user:123",withoutProfiles(path,setOf(12)))
        assertEquals("$homePage|$profilesPage",withoutProfiles(path,setOf(12,123)))
        assertEquals("$homePage|$profilesPage|$menuPage",withoutProfiles("$path|$menuPage",setOf(12,123)))
    }

    @Test fun validateKnownRoutesAndRejectBrokenLinks() {
        for (route in destinations+listOf("user:12","user:12>$payPage","user-group:4","task:4","archive:5:4",
            "server:2","server-group:3","identity:1","service:25:12>$withdrawalsPage","plan:5>$servicesPage",
            "group:2>$eventsPage","queue:3>"+ReadSection.JOBS.route,swaggerPage)) assertTrue(route,isHubRoute(route))
        for (route in listOf("","unknown","user:0","user:bad","user:7>missing","service:5:0>$servicesPage",
            "task:-4","user-group:0","plan:abc>$servicesPage","user:2>$homePage","user:1>user:2>$payPage",
            ReadSection.VERSIONS.route)) assertFalse(route,isHubRoute(route))
    }

    @Test fun versionsNeverCopyUnrelatedFields() {
        val info=VersionInfo.parse(JSONObject("""{"version":"3.10.0","commitSha":"123abcd","extra":"ignored"}"""))!!
        assertEquals("3.10.0",info.version)
        assertEquals("123abcd",info.commit)
        assertNull(VersionInfo.parse(JSONObject("""{"version":"<html>"}""")))
    }
}
