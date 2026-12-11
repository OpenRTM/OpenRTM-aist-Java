package jp.go.aist.rtm.RTC.util;

import org.omg.PortableServer.Servant;
import jp.go.aist.rtm.RTC.Manager;

public class ManagerServantUtil {
    public static void createManagerCORBAServant(Manager mgr,Servant servant) throws Exception {

        mgr.getPOA().activate_object( servant );
        org.rustorb.OrbImpl orb = (org.rustorb.OrbImpl)mgr.getORB();
        org.omg.CORBA.Object ref = mgr.getPOA().servant_to_reference(servant);
        // corbaloc:iiop:1.2@host:port/manager
        orb.register_object_key("manager", ref);
        orb.register_initial_reference("manager", ref);
    }
}
