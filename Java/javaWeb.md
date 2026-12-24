# Web服务器
想要别人能够通过网络访问到自己的资源和程序，需要下载`web服务器软件`来负责处理协议以及实现部署。

web服务器可以：

1. 封装HTTP协议（网络请求），便于web开发
2. 部署web项目，使其能够通过浏览器访问

## Tomcat服务器
Tomcat 内置了 HTTP 连接器（Connector），负责处理原始的 HTTP 请求和响应；同时它本身是 Servlet 容器，负责按照 Servlet 规范运行程序。Tomcat 会把 HTTP 请求封装成 `ServletRequest` / `HttpServletRequest` 等对象，调用业务代码实现的 Servlet，再把 `ServletResponse` 的结果写成 HTTP 响应。Servlet 不是网络协议，而是 Java 侧的规范/接口约定。

工作流程如下：
1. Client发送http请求给服务器（tomcat）
2. Connector 解析 HTTP 请求，得到请求方法、路径、请求头等
3. 按「域名 → 应用 → 应用内路径」定位目标：Host（域名）→ Context（Web 应用）→ 本应用内的 Servlet 映射
4. 请求会先经过 Filter 链，再交给目标资源：静态资源默认由 DefaultServlet 返回，JSP 由 JspServlet 处理，动态资源则是 url-pattern 匹配到的 Servlet 实现类（Tomcat 知道 Servlet 接口，能按规范调用它，Servlet 相当于服务器和 Java 业务代码共同遵循的规则）
5. Tomcat 把 Servlet 写的响应内容封装成 HTTP 响应返回给客户端

### 核心结构：Host、Context 与 Servlet 映射

```
Server（一个 Tomcat 实例）
└─ Service
   ├─ Connector（端口，如 8080）
   └─ Engine
      └─ Host（虚拟主机，按域名区分）
         └─ Context（一个 Web 应用，按上下文路径区分）
            ├─ Filter 链
            └─ Servlet（按应用内的 url-pattern 匹配）
```

一个请求要经过多层定位，而不是只靠 url-pattern。以 `http://localhost:8080/shop/items` 为例：

- `8080`：Connector（端口）
- `localhost`：Host（从 Host 请求头取，按域名选择虚拟主机）
- `/shop`：Context（应用的上下文路径）
- `/items`：本应用内的 Servlet url-pattern

各层作用：

- **Host：虚拟主机**。同一个 Tomcat、同一个端口可以服务多个域名（如 `www.a.com`、`www.b.com`），DNS 都解析到同一台机器，Tomcat 根据请求头里的 Host 选择对应配置；本地开发默认就是 `localhost`。
- **Context：一个 Web 应用**，也是多应用隔离的单位。每个应用都有独立的上下文路径、`web.xml`、类加载器、`ServletContext` 和 Session。
- **Servlet 映射**：只在所属 Context 内生效。

因此 `url-pattern` 不能单独完成全局路由：它属于某个应用的配置，不同应用可以使用相同的 `url-pattern` 而不冲突：

```
App A（Context: /shop）:  /items → ShopItemServlet
App B（Context: /admin）: /items → AdminItemServlet

/shop/items  → ShopItemServlet
/admin/items → AdminItemServlet
```

同一应用内的映射有优先级：精确匹配 > 最长路径前缀 > 扩展名匹配 > 默认 `/`。

上下文路径的来源：
- `shop.war` 放到 webapps 下，默认 Context 为 `/shop`
- `ROOT.war` 的 Context 为 `/`
- IDEA 部署配置里的 Application context
- Spring Boot 的 `server.servlet.context-path`

### Filter（过滤器）

Filter 不负责路由，不会选择目标 Servlet，它是应用内部的一条拦截链：请求先经过 Filter，再进入匹配到的 Servlet，响应按相反顺序返回。

```
请求 → Filter1 → Filter2 → 目标 Servlet → 响应原路返回
```

- 作用：统一做编码、鉴权、日志、CORS、请求/响应包装等横切逻辑
- 属于应用自己的代码，通过 web.xml 或 @WebFilter 注册，可以配置 URL 模式、顺序以及作用范围
- 最终交给哪个 Servlet 仍由 Servlet 映射决定；Filter 的 URL 配置只是规定哪些请求要经过它
- Tomcat 容器层有类似机制的 Valve；Filter 则是 Servlet 规范里应用层的组件

### TomCat下载、配置、启动

下载地址：https://tomcat.apache.org/ 选择版本下载zip，解压就行，不需要安装过程。

配置端口： 修改conf/server.xml文件中的Connector port

````
<Connector port="9000" protocol="HTTP/1.1"
            connectionTimeout="20000"
            redirectPort="8443"
            maxParameterCount="1000"
            />
````

日志乱码： 修改conf/logging.properties中的java.util.logging.ConsoleHandler.encoding，将UTF-8改为GDK

启动：双击bin/startup.mat

部署项目： 要将项目部署到服务器上，只需要将项目放到webapps目录下即可

### Tomcat目录结构
![Alt text](pic/tomcatDir.png)

### 注意
springboot中的起步依赖也包含了tomcat，但那个相当于又下载了一个`内嵌tomcat`，与这个单独下载的不是同一个程序。

- Spring MVC 场景下，Tomcat 通常只把 `/` 映射给 `DispatcherServlet`；Controller 上的 `@RequestMapping` 是 Spring 自己匹配的，不是 Tomcat 的 url-pattern。
- 内嵌 Tomcat 时通常没有 web.xml，上下文路径通过 `server.servlet.context-path` 配置。

**IDEA 配置 Tomcat**

见/Editor/idea.md里的笔记


# Servlet

## Sevlet体系结构

Servlet是程序员和服务端之间的约定，程序员根据这个接口构建实现类，服务端根据这个接口使用实现类。但Servlet是很泛型的一个接口，为了方便使用，还有protocal specific的Servlet子接口，例如常见的HttpSevlet。

HttpSevlet继承Sevlet，所以服务器端不需要了解HttpSevlet是什么，它依旧是调用service方法就行。而HttpSevlet是实现了Sevlet接口，添加一些http常用的功能，从而构建成了一个抽象类，从而方便程序员实现Sevlet。而它放到了Sevlet-api依赖中，成为了一种规范，所以我们可以直接使用。


## quick start

1. 创建WEB项目并且添加依赖 (javaEE就不需要了)

    由于Servlet不是javeSE的一部分，需要先引入依赖
    ```
    <dependency>
      <groupId>jakarta.servlet</groupId>
      <artifactId>jakarta.servlet-api</artifactId>
      <version>6.1.0</version>
      <scope>provided</scope>
    </dependency>
    ```

2. JAVA文件夹下创建类实现Sevlet接口

    ```java
    public class HelloServlet implements Servlet {
        @Override
        public void init(ServletConfig servletConfig) throws ServletException {

        }

        @Override
        public ServletConfig getServletConfig() {
            return null;
        }

        @Override
        public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
            System.out.println("service is started");
        }

        @Override
        public String getServletInfo() {
            return null;
        }

        @Override
        public void destroy() {

        }
    }
    ```

3. 配置Web.xml文件

    ```
    <servlet>
        <servlet-name>demo1</servlet-name>
        <servlet-class>com.cain.servlets.HelloServlet</servlet-class>
    </servlet>
    <servlet-mapping>
        <servlet-name>demo1</servlet-name>
        <url-pattern>/demo1</url-pattern>
    </servlet-mapping>
    ```

4. IDEA中配置TOMCAT，并部署webapp，然后启动（详情看Editor/idea.md）
5. 如果启动成功（能看见index.jsp）但是报错：Servlet实例化失败，应该是Servlet的maven依赖和Tomcat的版本不匹配

## 生命周期

**1. 初始化**

Tomcat通过反射技术，使用全类名创建Servlet，创建之后调用servlet的init方法。该方法只会在servlet被创建后调用一次：

```java
@Override
public void init(ServletConfig servletConfig) throws ServletException {
    System.out.println("init...");
}
```

此外，servlet的创建时机也是可以设置的：如果load-on-startup为0或者正数，则启动服务器时创建；如果是负数（也是默认值），则是servlet被访问时创建。
```
<servlet>
    <servlet-name>demo1</servlet-name>
    <servlet-class>com.cain.servlets.HelloServlet</servlet-class>
    <load-on-startup>1</load-on-startup>
</servlet>
```

**2. 运行**

Servelet每次运行都会调用service方法
```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    System.out.println("service2 is started");
}
```

**3. 销毁**

通过destroy方法销毁，在类被销毁时调用
```java
@Override
public void destroy() {
    System.out.println("destroy...");
}
```



## Request请求

程序员和服务器之间除了Sevlet接口的约定外，还有SevletRequest和SevletResponse接口的约定。服务器会按照接口将它实际收到的请求给封装起来，也会按照接口将response中的消息给返回给客户端。

具体流程为：在Tomcat接受的请求后，它会创建ServletRequest和ServletResponse的实现类，并且用它们作为参数调用servlet的service方法。那service方法可以用ServletRequest查看请求消息，并且用ServletResponse存储返回结果。

### Request、Resonpse体系结构

类似的，SevletRequest只是泛型的接口，针对不同的网络协议应该有更具体的接口，例如常见的HttpSevletRequest。HttpSevletRequest继承了SevletRequest接口，并且增加了一些方法来获取http特定的消息。

不过不同于Servlet的体系结构，此时不需要程序员来实现特定接口，而是服务器根据它收到实际网络请求类型来构建对应的特定实现类。由于HttpSevletRequest继承于SevletRequest，服务器可以将HttpSevletRequest传给service方法的SevletRequest参数，程序员只需要进行类型转换就行了（如果用了对应的HttpSevlet，这个抽象类已经做了类型转换，这一步都免了）。

Response也是同理，tomcat根据特定的网络请求类型来创建特定的Response类。

### Request作用

在实际网络请求中的数据都可以在SevletRequest中取出来，由于API繁多，到时候查文档就行。下边是取URL中参数的例子：

```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    HttpServletRequest httpServletRequest = (HttpServletRequest) servletRequest;

    System.out.println(httpServletRequest.getQueryString());
}
```

此外，功能复杂时可能需要多个servlet协助，可以实现servlet跳转并且共享信息：

demo1
```java
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    HttpServletRequest httpServletRequest = (HttpServletRequest) servletRequest;
    // 设置共享数据
    String msg = "msg from demo1";
    httpServletRequest.setAttribute("msg",msg);

    // servlet跳转
    RequestDispatcher dispatcher = httpServletRequest.getRequestDispatcher("/demo2");
    dispatcher.forward(httpServletRequest,servletResponse);
}
```

demo2
```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    // 获取共享数据
    System.out.println(servletRequest.getAttribute("msg"));
}
```

### Reponse作用

与Request类似，HTTP响应体中的内容都可以在response对象中设置，像状态码，响应体之类的

```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    HttpServletResponse httpServletResponse = (HttpServletResponse) servletResponse;
    // 响应字符
    httpServletResponse.getWriter().write("<h1>my response<h1>");
}
```

也可以实现重定向功能，注意这个不同于Servlet跳转。Servlet跳转是内部进行的，对外不可见；而重定向是返回一个重定向消息给客户端，客户端再次发送http请求
```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    HttpServletResponse httpServletResponse = (HttpServletResponse) servletResponse;
    HttpServletRequest httpServletRequest = (HttpServletRequest) servletRequest;

    // 获取资源前缀
    String contextPath = httpServletRequest.getContextPath();
    // url跳转
    httpServletResponse.sendRedirect(contextPath+"/demo2");
}
```

## ServletContext 对象

前边的Requset.setAttribute可以保证在一个request请求中的不同servlet共享信息；而ServletContext则是允许在整个项目运行过程中共享信息。（也就是tomcat不重启部署的项目，信息就一直存在）

注意：每个 Web 应用（Context）都有自己独立的 ServletContext，不同应用之间不共享；Session 默认也按 Context 隔离。

demo1
```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    HttpServletResponse httpServletResponse = (HttpServletResponse) servletResponse;
    HttpServletRequest httpServletRequest = (HttpServletRequest) servletRequest;

    // 设置ServletContext信息
    String globalMsg = "this is a global message";
    servletRequest.getServletContext().setAttribute("msg",globalMsg);

    // url跳转
    String contextPath = httpServletRequest.getContextPath();
    httpServletResponse.sendRedirect(contextPath+"/demo2");
}
```

demo2
```java
@Override
public void service(ServletRequest servletRequest, ServletResponse servletResponse) throws ServletException, IOException {
    ServletContext servletContext = servletRequest.getServletContext();
    servletResponse.getWriter().write((String) servletContext.getAttribute("msg"));
}
```

## 注解替代web.xml

web.xml 用于配置应用的 Servlet、Filter、Listener，以及 URL 映射、欢迎页、错误页、Session 等；其中最常用的是把 URL 映射到 Servlet。Servlet 3.0 之后，可以用 @WebServlet 注解替代映射配置：

```
// 映射url到当前servlet
@WebServlet("/demo2")
public class HelloServlet implements Servlet {
}
```

（web.xml内可以不写映射，但是如果我删除web.xml的话会报错）

### 一个Servlet匹配多个url

如果希望一个servlet匹配多个url有两种方法：

一种是通过列表
```
@WebServlet({"/demo2","/ddd"})
```

另一种是通过正则表达式
```
@WebServlet("*.test")
```

# 跨域问题

## 同源策略与 CORS

### 它要解决什么问题

浏览器里可能同时开着多个网站的页面，而且浏览器会自动为某个网站带上它的 Cookie（登录态）。

假设你登录了 bank.com，又用同一个浏览器打开了恶意网站 evil.com。如果没有任何限制，evil.com 的脚本就可能借你浏览器里的登录态去读取 bank.com 接口的响应、访问 bank.com 的 iframe 页面内容，或者读取它存在浏览器里的数据。

因此同源策略由浏览器执行：给每个「源」划定隔离边界，一个源的脚本不能读取另一个源的数据，也不能控制另一个源的页面。

关键点：同源策略限制的是「读/访问」，不是「发请求」。

```html
<!-- 这些请求都可以跨源发出去 -->
<img src="https://bank.com/xxx">
<form action="https://bank.com/xxx" method="post">
```

请求能发给目标服务器，服务器也会处理它，但 evil.com 的 JS 读不到跨源响应。因此同源策略防的是跨源数据泄露，**不防 CSRF（跨站请求伪造）**：请求本身可能已经产生副作用，这是另一类问题。

### 源（origin）

- **源（origin）= 协议 + 主机 + 端口**，三者完全一致才算同源
  - `https://example.com` 和 `http://example.com` 不同源（协议不同）
  - `https://example.com` 和 `https://example.com:8080` 不同源（端口不同）
  - `https://a.example.com` 和 `https://b.example.com` 不同源（主机不同）
- CORS、DOM 访问、`localStorage` 等按「源」判断

### 同源策略限制什么

1. **跨源响应读取**：`fetch` / XHR 向另一个源发请求时，响应默认不能交给 JS，除非目标服务器通过 CORS 明确允许。
2. **跨源 DOM 访问**：页面可以嵌入另一个源的 iframe，但拿不到它内部的 DOM；跨源窗口之间的通信要用 `postMessage` 这类受控方式。
3. **源专属存储**：`localStorage`、`sessionStorage`、`IndexedDB` 等按 origin 隔离，一个源的脚本读不到另一个源存的数据。

Cookie 不按同源策略的 origin 隔离，它有自己的规则，属于另一套体系，详见后面的「Cookie 与跨站」和 Cookie 章节。

同源策略限制什么、CORS 能放宽什么的对照：

| 行为 | 是否受同源策略限制 | CORS 能放宽吗 |
| --- | --- | --- |
| `fetch` / XHR 读取跨源响应 | 是，默认拿不到响应内容 | 能，服务器返回 CORS 允许头后浏览器才交给 JS |
| 访问跨源 iframe / window 的 DOM | 是 | 不能，跨源通信要用 `postMessage` |
| `localStorage` / `sessionStorage` / `IndexedDB` | 是，按 origin 隔离 | 不能 |

总结：同源策略是浏览器按 origin 划出的安全边界，覆盖响应、DOM、存储等；CORS 只是目标服务器对“跨源响应读取”这一项开出的受控例外。CORS 不会放宽 DOM 访问和 `localStorage`，也不会绕过服务端的鉴权和 CSRF 防护。

### CORS

CORS（跨域资源共享）是同源策略的受控例外：服务器主动声明允许哪些源读取它的响应，具体的检查由浏览器执行。

- 浏览器发跨源 `fetch` / XHR 请求时会带上 `Origin` 请求头，表明请求来自哪个源。
- 服务器用 `Access-Control-Allow-Origin` 等响应头声明允许的源。
- **简单请求**（如 GET/POST/HEAD 且只带简单请求头）会直接发出去；浏览器收到响应后，再按 CORS 响应头决定要不要把响应交给 JS。没有授权时，JS 读不到响应，但请求本身已经到达服务器。
- **复杂请求**（非简单方法、自定义请求头、特定 Content-Type 等）会先发一个 `OPTIONS` 预检请求，预检通过后才发真正的请求。
- `<img>`、`<script>`、表单提交这类跨源加载不经过 CORS 检查，但也读不到响应内容。

如果跨源请求要携带 Cookie：

- 客户端必须显式开启凭证：`fetch` 用 `credentials: 'include'`，XHR 用 `withCredentials = true`；跨源请求默认不带 Cookie。
- 服务器要返回具体的 `Access-Control-Allow-Origin`（不能是 `*`），并返回 `Access-Control-Allow-Credentials: true`，浏览器才允许 JS 读取响应。
- 这些 CORS 响应头本身只影响「响应能不能被 JS 读」，不会决定浏览器在真实请求里带不带 Cookie；但非简单跨源请求会先预检，预检不通过时真实请求根本不会发出。Cookie 本身的规则见后面的「Cookie 与跨站」小节。

CORS 不是 CSRF 防御：简单请求可能已经被发出并产生副作用。防止被诱导发起的状态变更，要靠 `SameSite`、CSRF Token、`Origin`/`Referer` 校验以及服务端鉴权。

#### CORS 由谁配置、由谁执行

- **服务器**：配置 CORS 规则并返回相应的响应头，声明允许哪些源、哪些方法、哪些请求头；带凭证时还要返回 `Access-Control-Allow-Credentials: true`，并对预检请求 `OPTIONS` 正确响应。
- **浏览器**：自动在跨源请求中带上 `Origin`，收到响应后按 CORS 响应头判断能不能把响应交给 JS；真正执行检查的是浏览器。
- **前端**：正常发起请求；跨源请求要携带 Cookie 时需要显式设置 `credentials: 'include'`（XHR 用 `withCredentials = true`）。前端自己无法绕过 CORS。

例如前端在 `https://app.example.com`，后端可以这样配置：

```http
Access-Control-Allow-Origin: https://app.example.com
Access-Control-Allow-Methods: GET, POST
Access-Control-Allow-Headers: Content-Type
Access-Control-Allow-Credentials: true
```

这里说的“可信任的前端”，准确说是**允许的源（origin）**：

- 按「协议 + 主机 + 端口」匹配，不是按页面 URL 或用户匹配
- 一般配置白名单，只允许自己的前端域名读取
- 可以用 `*` 允许任意源，但带凭证时不能用 `*`
- 带凭证本身不会触发预检；带凭证的请求如果属于非简单请求，同样要先通过预检
- 预检响应同样要允许该源，不能对带凭证的请求使用 `*`
- 在 Spring Boot 中可以用 `@CrossOrigin`、全局 CORS 配置或 `CorsFilter`；也可以在 Nginx 或网关层配置

注意：CORS 不是服务器端的鉴权。它只约束“浏览器里的其他源 JS 能否读取响应”，用 `curl`、Postman 或原生客户端直接请求不受 CORS 限制。服务器自己的登录校验、权限控制和 CSRF 防护仍然要做。

## Cookie 与跨站

Cookie 有自己的作用域和发送规则，不属于同源策略。直观理解：**CORS 和同源策略按「源」判断，Cookie 跨站相关规则按「站」判断。**

一个例子：页面在 `https://app.example.com/page`，要请求 `https://api.example.com/data`。

- 页面源 = `https://app.example.com`，目标源 = `https://api.example.com`（源 = 协议 + 主机 + 端口）→ 源不同，跨源，要过 CORS。
- 两者的站都是 `https://example.com`，平时简写为 `example.com`（站 = 协议 + 可注册域名，不看端口）→ 同站，`SameSite` 通常不会拦 Cookie。
- 但同站不等于 Cookie 一定能共享：`app.example.com` 的 host-only Cookie 不会发给 `api.example.com`，设置 `Domain=example.com` 才能共享。

### Cookie 的作用域与发送规则

Cookie 不按 origin 隔离，而是有自己的域名/路径规则，可以在不同源之间共享（例如 `api.example.com` 可以共享父域 `example.com` 的 Cookie）。浏览器每次发请求时，根据目标 URL 和请求上下文决定带不带某个 Cookie：

- `Domain`：不写时是 host-only Cookie，只发给当前主机名；写了 `Domain=example.com`，则 `example.com` 及其子域名的请求都可以带上该 Cookie（还要满足其他属性）。`Domain` 必须是当前请求域名的父域名或自身，不能是公共后缀。
- `Path`：控制匹配的路径；不写时按默认路径规则。
- `Secure`：只在 HTTPS 下发送。
- `SameSite`：控制跨站请求是否携带。取值为 `Strict`、`Lax`、`None`；`None` 需要同时设 `Secure`；未指定时多数现代浏览器按 `Lax` 处理。
- `HttpOnly`：禁止 JS 通过 `document.cookie` 读取，但浏览器发送时不受影响。
- Cookie 不区分端口，协议只通过 `Secure` 约束，所以它不是「同源」的概念。
- 跨源请求的 `credentials` 设置决定浏览器是否附带 Cookie；跨站场景下还要满足 `SameSite` 的要求。

服务器的 `Set-Cookie` 也只能给自己设置 Cookie：

- 响应只能设置当前请求主机名或它的父域名的 Cookie，不能设置无关域名的 Cookie。例如 `api.example.com` 可以设置 `Domain=example.com`，但 `api.com` 不能设置 `Domain=bank.com`，原因是域名不匹配，而不是「不同源」。
- `Domain`、`Path` 都是可选的，不是必须的；不写 `Domain` 就是只属于当前主机名的 host-only Cookie。
- 跨站嵌入的响应仍可能设置它自己的 Cookie，但浏览器可能限制第三方 Cookie，这属于另一层规则。

### 跨源请求中的 Cookie

页面 `https://app.example.com/page` 用 `fetch` 发送 JSON POST 请求到 `https://api.example.com/data`，并设置 `credentials: 'include'`：

1. 页面源是 `https://app.example.com`，目标源是 `https://api.example.com`，两者源不同，跨源，要走 CORS。
2. 两者的站都是 `example.com`，同站，所以 `SameSite` 不拦 Cookie。
3. JSON 请求属于非简单请求，浏览器先发不带 Cookie 的 `OPTIONS` 预检。
4. 预检通过后，浏览器带上与 `api.example.com` 匹配的 Cookie，发出真实请求。
5. 服务器返回具体源 `Access-Control-Allow-Origin: https://app.example.com` 和 `Access-Control-Allow-Credentials: true` 后，JS 才能读响应。

跨站示例：页面 `https://app.example.com/page` 用 `fetch` 发送 JSON POST 请求到 `https://api.other.com/data`，并设置 `credentials: 'include'`：

1. 页面源是 `https://app.example.com`，目标源是 `https://api.other.com`，跨源；页面站是 `example.com`，目标站是 `other.com`，跨站。
2. 跨站时 `SameSite` 会参与判断：目标域上 `SameSite=Lax`/`Strict` 的 Cookie 不会随这个 `fetch` 发送；要带 Cookie，需要该 Cookie 是 `SameSite=None; Secure`。
3. 即使设置了 `SameSite=None; Secure`，如果浏览器按第三方 Cookie 策略拦截，Cookie 仍然不会带。
4. JSON 请求属于非简单请求，浏览器先发不带 Cookie 的 `OPTIONS` 预检。
5. 预检通过后，浏览器带上与 `api.other.com` 匹配且允许发送的 Cookie，发出真实请求。
6. 服务器返回具体源 `Access-Control-Allow-Origin: https://app.example.com` 和 `Access-Control-Allow-Credentials: true` 后，JS 才能读响应。

#### 用 Nginx 解决前后端分离的跨源/跨站问题

在同一个 Nginx `server` 块里，把前端页面和接口都代理到 `https://app.example.com` 下：

```nginx
location / {
    root /usr/share/nginx/html;
    try_files $uri $uri/ /index.html;
}

location /api/ {
    proxy_pass http://127.0.0.1:8080;
    proxy_set_header Host $host;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

前端请求 `/api/...`，而不是直接请求 `https://api.example.com/...`。这样浏览器看到的页面和接口都是 `https://app.example.com`：同源、同站，不用 CORS，不会触发 `OPTIONS` 预检，Cookie 也按 `app.example.com` 正常携带。后端返回的 Cookie 不要写死后端域名，通常不设 `Domain`，并保证 `Path` 能匹配前端的请求路径。

如果前端和接口仍用不同域名，Nginx 只能帮忙返回 CORS 响应头和处理 `OPTIONS`；带 Cookie 还需要前端 `credentials: 'include'`、`Access-Control-Allow-Origin` 写具体源、`Access-Control-Allow-Credentials: true`。跨站时 Cookie 还要设 `SameSite=None; Secure`，并且绕过不了浏览器的第三方 Cookie 限制，所以最好还是反代成同源。

## 跨站请求伪造（CSRF）

你已登录 `https://bank.com`，浏览器里保存着 `bank.com` 的 Cookie。这时打开恶意网页 `https://evil.com`，它自动提交一个表单：

```html
<form action="https://bank.com/transfer" method="post" id="f">
  <input name="to" value="attacker">
  <input name="money" value="1000">
</form>
<script>document.getElementById("f").submit();</script>
```

浏览器提交表单时，会自动带上 `bank.com` 的 Cookie（假设该 Cookie 允许跨站携带，比如设置了 `SameSite=None; Secure`），服务器看到是已登录用户，就执行了转账。攻击者并没有读到 Cookie，只是借浏览器会自动带 Cookie 这一点，替你发出了请求，这就是 CSRF。

**CORS 挡不住它**：CORS 只限制 `evil.com` 的 JS 能不能**读取** `bank.com` 的响应；表单提交、`<img>` 这类跨站请求不经过 CORS 检查，请求和 Cookie 照发。CORS 管的是“响应能不能读”，不是“请求会不会发”或“Cookie 会不会被利用”。

防护手段：

- Cookie 设置 `SameSite=Lax` 或 `Strict`，让跨站请求默认不携带 Cookie；确实需要跨站时才用 `SameSite=None; Secure`。
- 使用 CSRF Token，服务端校验请求里的随机令牌。
- 校验 `Origin` / `Referer`。
- 修改数据的接口不要用 GET，关键操作加二次验证。

# 会话技术

在 Web 开发中，“会话（Session）”是指用户与服务器之间的一次交互过程。（是一个概念，不是特定的操作）

* 目的：是在用户与服务器之间保持状态。
* 功能：在一次会话的范围内的多次请求间,共享数据。
* 技术实现：
  * Cookie--共享数据存在客户端
  * Session--共享数据存在服务端

* 一次会话：浏览器第一次给服务器资源发送请求,会话建立,直到有一方断开为止。断开可能通过：会话过期，浏览器关闭，用户主动登出账号等
* 注意：Session一词多义，既指会话概念，也指特定的技术

## Cookie

Cookie 在跨源/跨站场景下的规则见前面的「跨域问题」章节。

### 基本原理

浏览器和服务器通信流程：

1. 浏览器第一次向服务器发送一个普通请求
2. 服务器发现是第一次访问，在响应头里添加 Set-Cookie 字段
3. 浏览器收到响应后，会将该cookie存储
4. 下次浏览器向服务器发送请求时，会自动把存储的 Cookie 放到请求的 Cookie 头中

模拟代码：

```java
@WebServlet("/demo1")
public class CookieDemo1 extends HttpServlet {
    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        // 1. 创建Cookie (注意：cookie的内容中不能有空格）
        Cookie cookie = new Cookie("cain", "some-message-about-cain");

        // 2. 发送Cookie
        resp.addCookie(cookie);

        System.out.println("cookie 发送完成");
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        doPost(req, resp);
    }
}
```

```java
@WebServlet("/demo2")
public class CookieDemo2 extends HttpServlet {
    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        // 3. 获取Cookie,打印cookie中的键值对
        Cookie[] cookies = req.getCookies();
        if(cookies != null) {
            for (Cookie cookie : cookies) {
                System.out.println(cookie.getName() + "=" + cookie.getValue());
            }
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        doPost(req, resp);
    }
}
```

代码图解：

![alt text](pic/cookie-1.png)

### cookie的细节

1. 一次可不可以发送多个cookie?
   * 可以。创建多个Cookie对象,使用response调用多次addCookie方法发送cookie即可。
  
2. cookie在浏览器中保存多长时间?
   * 默认情况下,当浏览器关闭后,Cookie数据被销毁

   * 使用setMaxAge(int seconds)方法可以持久存储
     1. 正数:将Cookie数据写到硬盘的文件中，并指定cookie存活时间,超时cookie文件自动失效
     2. 负数:使用默认存储（关闭浏览器则删除）
     3. 零:刪除cookie信息
   
3. cookie能不能存中文?
   * 在tomcat 8 之前 cookie中不能直接存储中文数据。
   * 在tomcat 8 之后,cookie支持中文数据。
  
4. cookie共享范围多大?
   1. 假设在一个tomcat服务器中,部署了多个web项目,那么在这些web项目中cookie能不能共享?
      * setPath(String path):设置哪个路径下的请求可以使用该cookie
      * 默认情况下cookie不能共享，因为默认情况下,setPath设置为当前的虚拟目录
      * 例如默认路径为localhost:8080/webappname，那么访问localhost:8080/webappname/hello是可以的；但是localhost:8080/webappname2/是不可以的
      * Path 匹配规则：请求路径等于 Path，或是以 `Path + "/"` 开头才会携带 Cookie，区分大小写
      * 示例：

        ```java
        Cookie cookie = new Cookie("user", "cain");
        cookie.setPath("/app");
        resp.addCookie(cookie);
        ```

        | 请求路径 | 是否携带 Cookie |
        |---|---|
        | `/app`、`/app/hello` | 携带 |
        | `/app2/hello` | 不携带（不是完整路径段前缀） |
        | `/other/hello` | 不携带 |

      * 注意：Path 和 Domain 是两个独立条件，两者都匹配浏览器才会发送 Cookie；Path 只决定路径范围，不能替代 Domain

   2. 不同的tomcat服务器间cookie共享问题?
      * setDomain(String path):设置哪个域名下的请求可以使用该cookie
      * 例如：setDomain(".baidu.com"),那么tieba.baidu.com和news.baidu.com中cookie可以共享

### Cookie的特点和使用场景


1. cookie存储数据在客户端浏览器（意味着容易丢失和篡改，不安全）

2. 浏览器对于单个cookie 的大小有限制(4kb)以及 对同一个域名下的总cookie数量也有限制(20个)
3. 移动端app不支持

* 使用场景
  1. cookie一般用于存出少量的不太敏感的数据
  2. 在不登录的情况下,完成服务器对客户端的身份识别


### 补充知识

* 查看浏览器中存储的cookie：在console中输入`document.cookie`

## Session

### 基本使用

```java
@WebServlet("/session1")
public class SessionDemo1 extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        // 第一次访问服务器：创建session并返回
        HttpSession session = req.getSession();
        session.setAttribute("msg","Hello Session");
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        this.doGet(req, resp);
    }
}
```

```java
@WebServlet("/session2")
public class SessionDemo2 extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        // 第二次访问服务器：读取session并打印
        HttpSession session = req.getSession();
        System.out.println(session.getAttribute("msg"));
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
        this.doGet(req, resp);
    }
}
```

### 基本原理

Session技术是依赖于Cookie技术的。

1. 浏览器第一次访问服务器，发送普通http请求
2. 服务器发现浏览器是第一次访问，创建Session并存储在服务器内存，然后在响应中添加字段set-cookie:SESSIONID来将session id作为cookie进行返回
3. 浏览器发现set-cookie字段，所以会存储session id作为cookie
4. 浏览器下次请求时，会添加seesion id这个cookie
5. 服务器收到请求时，也会发现session id这个cookie，去内存中找对应的session，从而实现数据共享

![alt text](pic/session-1.png)


### Session的细节

Session可以分为两部分: 
* Session对象：包含共享信息，存储在服务器内存
* Session ID：用来查找Session，作为Cookie存储在浏览器

所以Session的存储时间，失效时间都需要从这两方面考虑。但Session ID的存储，作用范围参考上述的cookie即可，下边讲一下Session对象的存储和销毁：

1. 服务器关闭时，Session对象是否删除？
   * 默认删除，因为Session存储在内存中
   * 但是在服务器关闭前，可以将Session存储到硬盘，下次启动时在读取（Tomcat默认就是这么做的）
     * Session钝化：将Session序列化并存储到硬盘
     * Session活化：将Seesion读取到内存

2. Session的存活时间是多久？
   * 默认是30分钟
   * 可以在web.xml文件或其它选项中进行配置
   * Session对象有删除方法，进行立即删除

3. Session对象的可见范围是多大？
   * 教程中没说，但是我觉得取决于Session所在内存是否在不同程序间共享
   * 至少不同服务器间，Session是不会共享的

### Session的特点

1. Session的数据存储在服务端
2. Session对存储内容的大小和类型没有限制
3. Session相对更安全

## 令牌

第一次连接时，服务器创建令牌并交给浏览器，浏览器存储令牌，并在会话中的每次请求使用令牌。

#### Json Web Token (JWT令牌)

![Alt text](pic/jwt.png)

令牌和cookie差不多，但是使用了签名技术，从而保证客户端无法对其修改。此外令牌技术并不依赖cookie，所以在移动端也可以使用。

从图中也可以看出，令牌只是单纯的字符串，并不依赖cookie或者其它机制，完全是自实现的。

注意：http 协议的header是可以自定义字段的。所以当用户登录成功并且获取jwt后，客户端可以自己决定如何存储jwt，只要在之后的请求中，在header添加自定义的字段来传输jwt即可。

````java
public class JWT {
    private static SecretKey key = Jwts.SIG.HS256.key().build();

    public static String generateJWT(Map<String,Object> load){
        String jwt = Jwts.builder().claims(load).signWith(key).compact();
        return jwt;
    }

    public static Map<String,Object> parsarJWT(String jwt){
        return Jwts.parser().verifyWith(key).build().parseSignedClaims(jwt).getPayload();
    }
}
````
