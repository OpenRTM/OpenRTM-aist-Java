package jp.go.aist.rtm.RTC.port;

import _SDOPackage.NVListHolder;
//import jp.go.aist.rtm.RTC.port.InPortProviderImpl;
import jp.go.aist.rtm.RTC.util.NVListHolderFactory;
import jp.go.aist.rtm.RTC.util.NVUtil;
import junit.framework.TestCase;

/**
 * <p>InPortProviderImplクラスのためのテストケースです。</p>
 */
public class InPortProviderImplTest extends TestCase {

    //private class InPortProviderImplMock extends InPortProviderImpl {
    private class InPortProviderImplMock extends InPortCorbaCdrProvider {
        
        public InPortProviderImplMock(
                String dataType, String interfaceType,
                String dataFlowType, String subscriptionType) {
            super();
            
            setDataType(dataType);
            setInterfaceType(interfaceType);
            setDataFlowType(dataFlowType);
            setSubscriptionType(subscriptionType);
            
            NVUtil.appendStringValue(m_properties, "PROPERTY_NAME1", "PROPERTY_VALUE1");
            NVUtil.appendStringValue(m_properties, "PROPERTY_NAME2", "PROPERTY_VALUE2");
        }
    }
    
    protected void setUp() throws Exception {
        super.setUp();
    }

    protected void tearDown() throws Exception {
        super.tearDown();
    }

    /**
     * <p>publishInterfaceProfile()メソッドをテストします。</p>
     * <p>取得した情報が期待値と一致するかどうかを確認します。確認する情報は次の4つです。
     * <ul>
     * <li>dataport.data_type</li>
     * <li>dataport.interface_type</li>
     * <li>dataport.dataflow_type</li>
     * <li>dataport.subscription_type</li>
     * </ul>
     * </p>
     */
    public void test_publishInterfaceProfile() throws Exception {

        InPortProvider provider = new InPortProviderImplMock(
                "DATA_TYPE", "INTERFACE_TYPE",
                "DATA_FLOW_TYPE", "SUBSCRIPTION_TYPE");
        
        NVListHolder prop = NVListHolderFactory.create();
        provider.publishInterfaceProfile(prop);
        assertEquals("INTERFACE_TYPE", NVUtil.toString(prop, "dataport.interface_type"));
        assertEquals("PROPERTY_VALUE1", NVUtil.toString(prop, "PROPERTY_NAME1"));
        assertEquals("PROPERTY_VALUE2", NVUtil.toString(prop, "PROPERTY_NAME2"));
    }

    /**
     * <p>publishInterface()メソッドのテストです。</p>
     * <p>次の点をテストします。
     * <ol>
     * <li>引数で渡したNameValueオブジェクトのインタフェースタイプが、ポートのそれと一致しない場合：<br />
     * Interface情報が取得されないことを確認する。</li>
     * <li>引数で渡したNameValueオブジェクトのインタフェースタイプが、ポートのそれと一致する場合：<br />
     * Interface情報を取得でき、それが期待値と一致することを確認する。</li>
     * </ol>
     * </p>
     */
    public void testPublishInterface() {

        InPortProvider provider = new InPortProviderImplMock(
                "DATA_TYPE", "INTERFACE_TYPE",
                "DATA_FLOW_TYPE", "SUBSCRIPTION_TYPE");
        
        NVListHolder mismatch = NVListHolderFactory.create();
        NVUtil.appendStringValue(mismatch, "dataport.interface_type", "DUMMY");
        assertFalse(provider.publishInterface(mismatch));
        assertEquals(-1, NVUtil.find_index(mismatch, "PROPERTY_NAME1"));
        assertEquals(-1, NVUtil.find_index(mismatch, "PROPERTY_NAME2"));

        NVListHolder match = NVListHolderFactory.create();
        NVUtil.appendStringValue(match, "dataport.interface_type", "INTERFACE_TYPE");
        assertTrue(provider.publishInterface(match));
        assertEquals("PROPERTY_VALUE1", NVUtil.toString(match, "PROPERTY_NAME1"));
        assertEquals("PROPERTY_VALUE2", NVUtil.toString(match, "PROPERTY_NAME2"));
    }
    
}
