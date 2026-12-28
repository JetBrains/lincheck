// Test fake, not upstream code: nacos-api's NamingFactory creates the naming service reflectively from the class
// name com.alibaba.nacos.client.naming.NacosNamingService (nacos-client, deliberately not on the classpath), so this
// class stands in for it. It has no state; NacosServiceManager only creates it, hands it out and calls shutDown().
// Generated from the 63 methods of com.alibaba.nacos.api.naming.NamingService in nacos-api 3.1.1.
package com.alibaba.nacos.client.naming

import com.alibaba.nacos.api.naming.NamingService
import com.alibaba.nacos.api.naming.listener.EventListener
import com.alibaba.nacos.api.naming.listener.FuzzyWatchEventWatcher
import com.alibaba.nacos.api.naming.pojo.Instance
import com.alibaba.nacos.api.naming.pojo.ListView
import com.alibaba.nacos.api.naming.pojo.ServiceInfo
import com.alibaba.nacos.api.naming.selector.NamingSelector
import com.alibaba.nacos.api.selector.AbstractSelector
import java.util.Properties
import java.util.concurrent.Future

@Suppress("unused", "UNUSED_PARAMETER")
class NacosNamingService(properties: Properties) : NamingService {
    private fun unsupported(): Nothing = throw UnsupportedOperationException("fake naming service")

    override fun registerInstance(serviceName: String?, ip: String?, port: Int) { unsupported() }
    override fun registerInstance(serviceName: String?, groupName: String?, ip: String?, port: Int) { unsupported() }
    override fun registerInstance(serviceName: String?, ip: String?, port: Int, clusterName: String?) { unsupported() }
    override fun registerInstance(serviceName: String?, groupName: String?, ip: String?, port: Int, clusterName: String?) { unsupported() }
    override fun registerInstance(serviceName: String?, instance: Instance?) { unsupported() }
    override fun registerInstance(serviceName: String?, groupName: String?, instance: Instance?) { unsupported() }
    override fun batchRegisterInstance(serviceName: String?, groupName: String?, instances: List<Instance>?) { unsupported() }
    override fun batchDeregisterInstance(serviceName: String?, groupName: String?, instances: List<Instance>?) { unsupported() }
    override fun deregisterInstance(serviceName: String?, ip: String?, port: Int) { unsupported() }
    override fun deregisterInstance(serviceName: String?, groupName: String?, ip: String?, port: Int) { unsupported() }
    override fun deregisterInstance(serviceName: String?, ip: String?, port: Int, clusterName: String?) { unsupported() }
    override fun deregisterInstance(serviceName: String?, groupName: String?, ip: String?, port: Int, clusterName: String?) { unsupported() }
    override fun deregisterInstance(serviceName: String?, instance: Instance?) { unsupported() }
    override fun deregisterInstance(serviceName: String?, groupName: String?, instance: Instance?) { unsupported() }
    override fun getAllInstances(serviceName: String?): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, groupName: String?): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, subscribe: Boolean): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, groupName: String?, subscribe: Boolean): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, clusters: List<String>?): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, groupName: String?, clusters: List<String>?): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, clusters: List<String>?, subscribe: Boolean): List<Instance>? = unsupported()
    override fun getAllInstances(serviceName: String?, groupName: String?, clusters: List<String>?, subscribe: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, healthy: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, groupName: String?, healthy: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, healthy: Boolean, subscribe: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, groupName: String?, healthy: Boolean, subscribe: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, clusters: List<String>?, healthy: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, groupName: String?, clusters: List<String>?, healthy: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, clusters: List<String>?, healthy: Boolean, subscribe: Boolean): List<Instance>? = unsupported()
    override fun selectInstances(serviceName: String?, groupName: String?, clusters: List<String>?, healthy: Boolean, subscribe: Boolean): List<Instance>? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, groupName: String?): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, subscribe: Boolean): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, groupName: String?, subscribe: Boolean): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, clusters: List<String>?): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, groupName: String?, clusters: List<String>?): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, clusters: List<String>?, subscribe: Boolean): Instance? = unsupported()
    override fun selectOneHealthyInstance(serviceName: String?, groupName: String?, clusters: List<String>?, subscribe: Boolean): Instance? = unsupported()
    override fun subscribe(serviceName: String?, listener: EventListener?) { unsupported() }
    override fun subscribe(serviceName: String?, groupName: String?, listener: EventListener?) { unsupported() }
    override fun subscribe(serviceName: String?, clusters: List<String>?, listener: EventListener?) { unsupported() }
    override fun subscribe(serviceName: String?, groupName: String?, clusters: List<String>?, listener: EventListener?) { unsupported() }
    override fun subscribe(serviceName: String?, selector: NamingSelector?, listener: EventListener?) { unsupported() }
    override fun subscribe(serviceName: String?, groupName: String?, selector: NamingSelector?, listener: EventListener?) { unsupported() }
    override fun unsubscribe(serviceName: String?, listener: EventListener?) { unsupported() }
    override fun unsubscribe(serviceName: String?, groupName: String?, listener: EventListener?) { unsupported() }
    override fun unsubscribe(serviceName: String?, clusters: List<String>?, listener: EventListener?) { unsupported() }
    override fun unsubscribe(serviceName: String?, groupName: String?, clusters: List<String>?, listener: EventListener?) { unsupported() }
    override fun unsubscribe(serviceName: String?, selector: NamingSelector?, listener: EventListener?) { unsupported() }
    override fun unsubscribe(serviceName: String?, groupName: String?, selector: NamingSelector?, listener: EventListener?) { unsupported() }
    override fun fuzzyWatch(groupNamePattern: String?, listener: FuzzyWatchEventWatcher?) { unsupported() }
    override fun fuzzyWatch(serviceNamePattern: String?, groupNamePattern: String?, listener: FuzzyWatchEventWatcher?) { unsupported() }
    override fun fuzzyWatchWithServiceKeys(groupNamePattern: String?, listener: FuzzyWatchEventWatcher?): Future<ListView<String>>? = unsupported()
    override fun fuzzyWatchWithServiceKeys(serviceNamePattern: String?, groupNamePattern: String?, listener: FuzzyWatchEventWatcher?): Future<ListView<String>>? = unsupported()
    override fun cancelFuzzyWatch(groupNamePattern: String?, listener: FuzzyWatchEventWatcher?) { unsupported() }
    override fun cancelFuzzyWatch(serviceNamePattern: String?, groupNamePattern: String?, listener: FuzzyWatchEventWatcher?) { unsupported() }
    override fun getServicesOfServer(pageNo: Int, pageSize: Int): ListView<String>? = unsupported()
    override fun getServicesOfServer(pageNo: Int, pageSize: Int, groupName: String?): ListView<String>? = unsupported()
    override fun getServicesOfServer(pageNo: Int, pageSize: Int, selector: AbstractSelector?): ListView<String>? = unsupported()
    override fun getServicesOfServer(pageNo: Int, pageSize: Int, groupName: String?, selector: AbstractSelector?): ListView<String>? = unsupported()
    override fun getSubscribeServices(): List<ServiceInfo>? = unsupported()
    override fun getServerStatus(): String? = unsupported()
    override fun shutDown() {}
}
