package jp.go.aist.rtm.RTC.executionContext;

import _SDOPackage.InvalidParameter;
import _SDOPackage.SDO;
import jp.go.aist.rtm.RTC.DataFlowComponentBase;
import jp.go.aist.rtm.RTC.Manager;
import junit.framework.TestCase;

public class PeriodicOrganizationTest extends TestCase {
    private Manager manager;
    private PeriodicECOrganization organization;

    @Override
    protected void setUp() {
        manager = Manager.init(new String[]{"-o", "naming.enable:NO",
                "-o", "manager.corba_servant:NO", "-o", "logger.enable:NO"});
        assertNotNull(manager);
        assertTrue(manager.activateManager());
        organization = new PeriodicECOrganization(component("owner"));
    }

    @Override
    protected void tearDown() {
        try {
            if (organization != null) {
                organization.removeAllMembers();
            }
        } finally {
            if (manager != null) {
                manager.shutdown();
            }
        }
    }

    public void testMembersCanBeAddedReplacedAndRemoved() throws Exception {
        DataFlowComponentBase first = component("first0");
        DataFlowComponentBase second = component("second0");
        assertTrue(organization.add_members(new SDO[]{first.getObjRef()}));
        assertEquals("first0", organization.get_members()[0].get_sdo_id());
        assertTrue(organization.set_members(new SDO[]{second.getObjRef()}));
        assertEquals(1, organization.get_members().length);
        assertEquals("second0", organization.get_members()[0].get_sdo_id());
        assertTrue(organization.remove_member("second0"));
        assertEquals(0, organization.get_members().length);
    }

    public void testUnknownPrefixDoesNotRemoveAnExistingMember() throws Exception {
        DataFlowComponentBase member = component("filter10");
        assertTrue(organization.add_members(new SDO[]{member.getObjRef()}));
        try {
            organization.remove_member("filter");
            fail("Removal must require the complete member ID");
        } catch (InvalidParameter expected) {
            assertEquals("filter10", organization.get_members()[0].get_sdo_id());
            assertEquals(1, member.get_organizations().length);
        }
    }

    private DataFlowComponentBase component(String name) {
        DataFlowComponentBase component = new DataFlowComponentBase(manager);
        component.setInstanceName(name);
        return component;
    }
}
