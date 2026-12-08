# Java 基础

* [类与面向对象](#类与面向对象)
* [函数式与反射](#函数式与反射)
* [集合](#集合)
* [异常](#异常)
* [IO](#io)
* [多线程](#多线程)
* [网络](#网络)

# 类与面向对象

## 类的三大特性

类的特性为：封装，继承和多态。其中多态稍微复杂一点，其表现形式为类方法的重写和父类引用子类。

## 可访问性 vs 作用域

### 两个概念

* **作用域（Scope，JLS 6.3）**：这个名字在这一行指向谁 —— 名字解析问题。
* **可访问性（Accessibility，JLS 6.6）**：指向的那个成员准不准用 —— 权限问题。

编译器先解析名字，再查权限，所以报错分两类。看例子最清楚。

#### 例 1：作用域过了，可访问性被拒

```java
class A {
    private int secret;
    void self() { secret = 1; }     // ok：同一个类体，名字命中且有权
}

class B {
    void f() {
        new A().secret = 1;         // error: secret has private access in A
    }
}
```

报错说的是「找到了但不准用」，而不是「找不到」——名字解析成功了，卡在第二个关卡。

#### 例 2：作用域就没过

```java
void f() {
    if (true) {
        int x = 1;
    }
    System.out.println(x);          // error: cannot find symbol: x
}
```

`x` 只在块内是名字，块外这个名字根本不存在，谈不上权限。

#### 例 3：protected 的报错属于哪一类

```java
// pack1.Father
public class Father {
    protected void protectedMethod() {
        System.out.println("This is protect method");
    }
}
```

```java
// pack2.Son —— 位置：不同包，子类
public class Son extends Father {
    public static void main(String[] args) {
        Son son = new Son();
        son.protectedMethod();   // ok：限定类型 Son 是子类

        Father f2 = new Son();
        f2.protectedMethod();    // error: protectedMethod has protected access in Father
    }
}
```

名字解析到了 `Father.protectedMethod`，作用域没问题；失败的是可访问性——`protected` 要求限定表达式的静态类型必须是子类，而 `f2` 的声明类型是 `Father`，实际指向什么对象没用。

#### 例 4：反直觉——「类外不可访问」不是规则

```java
class Outer {
    private int v = 1;
    class Inner {
        int get() { return v; }     // ok：Outer 和 Inner 同属一个 nest
    }
}
```

权限只认 JLS 6.6 的条文，不认「外面/里面」的直觉。

### 作用域：代码里在哪能写出这个名字

| 写什么 | 能用的范围 |
|---|---|
| 字段、方法 | 整个类体（实例方法、静态方法、构造器、嵌套类里都能直接写名字）|
| 局部变量 | 从声明那一行到所在 `{}` 结束 |
| 形参 | 整个方法体 |
| `for (int i …)` 的 `i` | for 头部 + 循环体 |
| 类名 | 整个 `.java` 文件 |

```java
class ScopeDemo {
    int field = 1;                     // 作用域：整个类体

    void work(int param) {             // param：整个方法体
        System.out.println(field);     // ok
        if (param > 0) {
            int local = 2;             // local：到这个 if 块结束
            System.out.println(local); // ok
        }
        // System.out.println(local);  // cannot find symbol
    }

    void other() {
        // System.out.println(param);  // cannot find symbol
        System.out.println(field);     // ok：字段跨方法
    }
}
```

### 可访问性：四个修饰符的边界

访问修饰符规定某个字段、方法或类能不能被访问。这个访问由两个因素决定：

1. `位置`：访问语句写在哪个类、哪个包里
2. `引用`：拿什么**声明类型**的引用去访问

访问语句一定在某个方法里，方法属于某个类，这就决定了位置；访问要经过引用，这就决定了第二个因素。

---

`A` 的成员能被谁访问：

| 修饰符 | 本类 | 同包 | 不同包子类 | 不同包非子类 |
|---|---|---|---|---|
| private | ✔ | ✘ | ✘ | ✘ |
| default | ✔ | ✔ | ✘ | ✘ |
| protected | ✔ | ✔ | ✔\* | ✘ |
| public | ✔ | ✔ | ✔ | ✔ |

\* 只能用 `this` 或子类类型的引用访问，不能用父类类型的引用，见下面的 `this.c`。

```java
package p1;
public class A {
    private   int a;
              int b;            // default
    protected int c;
    public    int d;
}
```

```java
package p2;
import p1.A;
public class B extends A {
    void f(A x, B y) {
        // x.a = 1;   private
        // x.b = 1;   不同包，default 不可用
        // x.c = 1;   protected，但限定类型是 A 不是子类
        x.d = 1;      // ok
        this.c = 1;   // ok：this 的类型是 B
        y.c = 2;      // ok：y 的类型是 B
    }
}
```

#### 判断流程：位置 + 引用

两步走，顺序不能反：

1. **先看位置**：访问语句所在的类，相对声明类 `A` 是哪种关系 —— 本类 / 同包 / 不同包子类 / 不同包非子类。
2. **再看引用**：只有 `protected` 需要看，看 `引用.成员` 里那个引用的**声明类型**是不是子类。

private / default / public 只看位置，引用这一关根本不参与。

拿上面的 `B.f` 走一遍，`A` 在 p1，`B` 在 p2：

| 代码 | 位置关 | 引用关 | 结果 |
|---|---|---|---|
| `x.c = 1` | 不是本类、不同包，但 B 是子类 → 过 | `x` 声明的类型是 `A`，不是子类 → ✘ | 报错 |
| `this.c = 1` | 同上 → 过 | `this` 的类型是 `B` → ✔ | ok |
| `y.c = 2` | 同上 → 过 | `y` 声明的类型是 `B` → ✔ | ok |
| `x.b = 1` | 不同包 → ✘（default 没有引用关） | — | 报错 |
| `x.a = 1` | 不在 `A` 本类内 → ✘（private 没有引用关） | — | 报错 |
| `x.d = 1` | 位置不限 → 直接过 | — | ok |

所以 `x.c` 和 `this.c` 的关键差别不在「哪个对象」，而在**你用什么声明类型的变量去写它**：`A x = new B()` 里，实际对象是 `B` 也没用。

#### 类本身只有两种修饰

* 顶层类：`public` 或什么都不写（包私有），没有 `private` / `protected`。
* 嵌套类：四个修饰符都可以。

#### 写代码时的三条

1. 局部变量只活在自己那个 `{}` 里，要跨块就把它提到共同的上一层块。
2. 字段和方法在整个类体内随便用，只有跨类才需要对象。
3. 跨类访问先问两句：同包吗？是子类吗？再查上表。

### 怎么一眼判断

看报错：`cannot find symbol` 是作用域；`has private access` / `has protected access` / `is not public` 是可访问性。

一句话：**作用域决定名字指向谁，可访问性决定能不能碰它**，两者都在编译期，与运行时对象无关。

## 静态变量

静态变量属于类变量，其内存在类加载时决定，赋值也是在类加载时完成。

### 静态变量的访问和创建
```java
public class MyTest {
    static int num = 0;

    public static void main(String[] args) {
        Student student = new Student();
        student.name = "cain";
        student.count = 10;

        System.out.println(student.name);
        System.out.println(student.count);

        // Student类型的空指针也能访问到静态变量
        student=null;

        System.out.println(student.count);
    }

    public void method1(){
        // 成员方法中，只能访问和修改静态变量，但不能创建静态变量！
//        static int count = 1;
        num++;
        System.out.println(num);
    }
}

class Student{
    String name;
    static int count;
}
```

这里有两个注意点：

* 成员方法不能创建静态变量：这是因为静态变量只能在类加载过程分配内存空间
* 空指针可以访问静态变量：因为静态变量根本不在堆区，对静态变量的访问不是通过引用来访问的

## 泛型

泛型是指类型也当作参数传递给类，接口或者方法，从而在运行时决定其类型。

### 三种泛型

```java
// 泛型接口
public interface GenericInterface <T>{
    public T sum(T a, T b);
}
```

```java
// 泛型类（并且实现泛型接口）
public class GenericClass<V extends Number> implements GenericInterface<V>{
    public V value;
    public V getValue(){
        return value;
    }
    public void setValue(V value){
        this.value = value;
    }

    @Override
    public V sum(V a , V b){
        double sum = (a.doubleValue()+b.doubleValue());
        return (V)Double.valueOf(sum);
    }

    public static void main(String[] args) {
        GenericClass<Integer> integerGenericClass = new GenericClass<>();
        integerGenericClass.setValue(30);
        System.out.println(integerGenericClass.getValue());
        System.out.println(integerGenericClass.sum(3,4));
        System.out.println();
    }
}
```

```java
//泛型方法
public class CommonClass {
    public <T> T getObject(Class<T> a) throws InstantiationException, IllegalAccessException {
        return a.newInstance();
    }

    public static void main(String[] args) throws ClassNotFoundException, InstantiationException, IllegalAccessException {
        CommonClass commonClass = new CommonClass();
        Object object = commonClass.getObject(Class.forName("generic.GenericClass"));
        GenericClass genericClass = (GenericClass) object;
        genericClass.setValue(11);
        System.out.println(genericClass.getValue());
    }
}
```

其中有些需要注意的地方：

* 泛型方法的返回类型为泛型时，接收的引用类型需要是Object

    ```
    Object object = commonClass.getObject(Class.forName("generic.GenericClass"))
    ```

* 泛型类或者泛型接口中使用泛型方法直接用就行，因为类名和接口名处已经声明了泛型了。而泛型方法需要在返回值前单独声明泛型

    ```
    public <T> T getObject(Class<T> a)
    ```

### 泛型的上下限

```java
public class BoundaryStudy {
    public static void showList(List<Object> list){
        for (int i = 0; i < list.size(); i++) {
            Object object = list.get(i);
            System.out.println(object);
        }
    }

    public static void showIntList(List<Integer> list){
        showList(list);     //error
    }

    public static void main(String[] args) {
        List integers= new ArrayList<Integer>();
        integers.add(3);integers.add(5);
        showList(integers); // ok
    }
}
```

上述代码showIntList中将List\<Integer\>传递给List\<Object\>不被允许；需要使用上下限泛型

详情见：https://www.cnblogs.com/jelly12345/p/15720521.html

## 接口

详见： https://www.runoob.com/java/java-interfaces.html

## Package

Package是Java中用来组织类和接口的一种机制。Package可以防止命名冲突，并且可以控制访问权限，还能提高代码的可维护性。

### Package的作用
1. 命名空间管理：Package提供了一个命名空间，允许开发者在不同的Package中使用相同的类名而不会发生冲突。
2. 访问控制：Package可以控制类和接口的访问权限。使用不同的访问修饰符（如public、protected、default和private）可以限制类成员的可见性。
3. 代码组织：Package帮助开发者将相关的类和接口组织在一起，便于管理和维护代码。

### 如何创建Package
1. 声明Package：在Java源文件的第一行使用`package`关键字声明Package名称。例如：
   ```java
   package com.example.myapp.utilities;
   ```

2. 创建目录结构：根据Package名称创建相应的目录结构。例如，上述Package名称对应的目录结构为`com/example/myapp/utilities/`。

3. 将Java源文件放入相应的目录中。

### Package的声明和使用
```java
// 声明Package
package com.example.myapp.utilities;
public class Utility {
    public static void printMessage(String message) {
        System.out.println(message);
    }
}
```

```java
// 使用Package
import com.example.myapp.utilities.Utility;
public class Main {
    public static void main(String[] args) {
        Utility.printMessage("Hello from Utility class!");
    }
}
```

# 函数式与反射

## 可变参数
````
public static void main(String[] args) {
    test(1,2,3);
}

public static void test(int ...args) {
    System.out.println(Arrays.toString(args));
}
````
可变参数本质上是一个`数组`,其声明方式是`类型...参数名`。

注意：1. 一个形参列表中只能有一个可变参数。 2. 可变参数只能放在形参列表最后

## Lambda表达式
用于简化`匿名内部类`的写法

格式为：(匿名类中`被重写的方法`的参数)->{方法体}

前提：只能用于`函数式接口`的匿名内部类，函数式接口指的是只包含一个抽象方法的接口。可选注解：@FunctionalInterface

简化规则：1. 参数类型可以忽略 2. 参数只有一个时，"()"也可以省略 3. 如果方法体只有一行代码，"{}"可以省略,同时也必须要省略"return"和";"。

````
@FunctionalInterface
interface Swimming{
    void swim();
}
public static void main(String[] args){
    Swimming s = ()-> System.out.println("the swimming func");
    s.swim();
}
````

## BiFunction
在 Java 8 中，BiFunction 是一个函数式接口，它和 Function 函数接口十分相似，它可以接受两个不同类型的参数（泛型 T 类型和 泛型 U 类型），然后返回一个其他类型的值（泛型 R 类型）。

源码:

```java
package java.util.function;

import java.util.Objects;

@FunctionalInterface
public interface BiFunction<T, U, R> {

    R apply(T t, U u);

    default <V> BiFunction<T, U, V> andThen(Function<? super R, ? extends V> after) {
        Objects.requireNonNull(after);
        return (T t, U u) -> after.apply(apply(t, u));
    }
}
```

使用示例：
```java
public class Java8BiFunction {

    public static void main(String[] args) {
        // 两个字符串长度和
        BiFunction<String, String, Integer> lengthBiFun = (s1, s2) -> s1.length() + s2.length();
        Integer length = lengthBiFun.apply("java", "www.byte.com");
        System.out.println(length);

        // x 的 y 次方
        BiFunction<Integer, Integer, Double> powBiFun = (i1, i2) -> Math.pow(i1, i2);
        Double pow = powBiFun.apply(2, 10);
        System.out.println(pow);
    }
}
```

## 方法引用
用于进一步简化lambda表达式。

使用场景：lambda表达式中，函数体只调用一次其它方法。而且lambda表达式的参数与其它方法的参数匹配。则可使用方法引用。

语法：`(p1,p2)->{其它方法(p1,p2)} 可以简化为"其它方法的类::其它方法"`。其中"其它方法"可以为静态方法或者实例方法，甚至可以为"p1.其它方法(p2)"，不过这默认第一个参数为主调参数。也可以为构造器方法，不过语法改为"类名::new"。

例子：
````
@FunctionalInterface
interface Swimming{
    void swim();
}
public static void main(String[] args){
    Swimming s = System.out::println;
    s.swim("call swim func");
}
````

## Classpath
参考文章：https://www.liaoxuefeng.com/wiki/1252599548343744/1260466914339296

classpath是JVM用到的一个环境变量，它用来指示JVM如何搜索class。

因为Java是编译型语言，源码文件是.java，而编译后的.class文件才是真正可以被JVM执行的字节码。因此，JVM需要知道，如果要加载一个abc.xyz.Hello的类，应该去哪搜索对应的Hello.class文件。

所以，classpath就是一组目录的集合，它设置的搜索路径与操作系统相关，windows下为：

```
C:\work\project1\bin;C:\shared;"D:\My Documents\project1\bin"
```

现在我们假设classpath是`.;C:\work\project1\bin;C:\shared`，当JVM在加载abc.xyz.Hello这个类时，会依次查找：

* <当前目录>\abc\xyz\Hello.class
* C:\work\project1\bin\abc\xyz\Hello.class
* C:\shared\abc\xyz\Hello.class

classpath只是声明去哪里找包，还需要把要用到class或者jar包下载到classpath下。注意：jar包是多个class文件的压缩包，相当于文件夹。我们不能直接import xxx.jar，因为我们真正要使用的还是class文件。正确做法是将jar包位置放到classpath中，import <class在jar包中的相对位置>，例如：

```
java -classpath ./hello.jar abc.xyz.Hello
```
这会去导入hello.jar包下的abc/xyz/Hello.class。

此外，jar包还可以包含一个特殊的/META-INF/MANIFEST.MF文件，MANIFEST.MF是纯文本，可以指定Main-Class和其它信息。JVM会自动读取这个MANIFEST.MF文件，如果存在Main-Class，我们就不必在命令行指定启动的类名，而是用更方便的命令：

```
java -jar hello.jar
```

如果是引用当前包下的类不需要`import`，如果是引用其它包下的类，则需要使用`import`关键字。

## 注解

参考文章： https://www.runoob.com/w3cnote/java-annotation.html


## Reflection 反射
详情看：https://pdai.tech/md/java/basic/java-basic-x-reflection.html#google_vignette

反射是用来获取类和操作类的，Java也提供了`Class`关键字来引用类。

其应用是可以从更高的层次上操作类，增强泛用性
### 获取类
    public static void main(String[] args) throws ClassNotFoundException{
        // 1. 类名.class
        Class s1 = Student.class;
        System.out.println(s1.getName());
        System.out.println(s1.getSimpleName());

        // 2. Class.forName()
        Class s2 = Class.forName("com.cain.Student");
        System.out.println(s2.getName());

        // 3. 对象.getClass()
        Student cain = new Student();
        Class s3 = cain.getClass();
        System.out.println(s3.getName());
    }


## 代理

参考连接：https://juejin.cn/post/6844903744954433544

### 代理模式

代理模式是常用的设计模式之一，其目标是将核心代码和非核心代码进行分离。

**代理模式角色**分为 3 种：

* Subject（抽象主题角色）：定义代理类和真实主题的公共对外方法，也是代理类代理真实主题的方法；

* RealSubject（真实主题角色）：真正实现业务逻辑的类；

* Proxy（代理主题角色）：用来代理和封装真实主题；

其结构如图：

![alt text](imgJavaBasic/javaFunc-Proxy.png)

根据代理类的构建时机可以分为：

* 静态代理：所谓静态也就是在程序运行前就已经存在代理类的字节码文件，代理类和真实主题角色的关系在运行前就确定了。

* 动态代理：而动态代理的字节码是在程序运行期间由JVM根据`反射`等机制动态的生成，所以在运行前并不存在代理类的字节码文件


### 静态代理

例如我们要实现一个计算器类，核心业务为计算功能，非核心业务为“在调用前打印一下”

接口
```java
public interface UserService {
    public void select();   
    public void update();
}

```

目标类
```java
public class UserServiceImpl implements UserService {  
    public void select() {  
        System.out.println("查询 selectById");
    }
    public void update() {
        System.out.println("更新 update");
    }
}
```

代理类
```java
public class UserServiceProxy implements UserService {
    private UserService target; // 被代理的对象

    public UserServiceProxy(UserService target) {
        this.target = target;
    }
    public void select() {
        before();
        target.select();    // 这里才实际调用真实主题角色的方法
        after();
    }
    public void update() {
        before();
        target.update();    // 这里才实际调用真实主题角色的方法
        after();
    }

    private void before() {     // 在执行方法之前执行
        System.out.println(String.format("log start time [%s] ", new Date()));
    }
    private void after() {      // 在执行方法之后执行
        System.out.println(String.format("log end time [%s] ", new Date()));
    }
}

```

### 动态代理

动态代理有两个实现：JDK动态代理和CGLIB动态代理。这里主要写JDK的作为了解。

#### JDK动态代理

JDK动态代理主要依赖java.lang.reflect.Proxy类，它有一个方法可以`动态创建`代理类。

1. 首先创建接口和目标类

    ```
    这里用之前的UserService例子
    ```

2. 创建Handler类要继承InvocationHandler
   ```java
   public class LogHandler implements InvocationHandler {
        Object target;

        public LogHandler(Object target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            before();
            Object result = method.invoke(target, args);  // 调用 target 的 method 方法
            after();
            return result;  // 返回方法的执行结果
        }
        // 调用invoke方法之前执行
        private void before() {
            System.out.println(String.format("log start time [%s] ", new Date()));
        }
        // 调用invoke方法之后执行
        private void after() {
            System.out.println(String.format("log end time [%s] ", new Date()));
        }
    }
   ```

3. 根据目标类和代理（InvocationHandler）来创建代理类
   ```java
       public static void main(String[] args) throws IllegalAccessException, InstantiationException {
        // 1. 创建被代理的对象，UserService接口的实现类
        UserServiceImp userServiceImpl = new UserServiceImp();
        // 2. 获取对应的 ClassLoader
        ClassLoader classLoader = userServiceImpl.getClass().getClassLoader();
        // 3. 获取所有接口的Class，这里的UserServiceImpl只实现了一个接口UserService，
        Class[] interfaces = userServiceImpl.getClass().getInterfaces();
        // 4. 创建一个将传给代理类的调用请求处理器，处理所有的代理对象上的方法调用
        //     这里创建的是一个自定义的日志处理器，须传入实际的执行对象 userServiceImpl
        InvocationHandler logHandler = new LogHandler(userServiceImpl);
        /*
		   5.根据上面提供的信息，创建代理对象 在这个过程中，
               a.JDK会通过根据传入的参数信息动态地在内存中创建和.class 文件等同的字节码
               b.然后根据相应的字节码转换成对应的class，
               c.然后调用newInstance()创建代理实例
		 */
        UserService proxy = (UserService) Proxy.newProxyInstance(classLoader, interfaces, logHandler);
        // 调用代理的方法
        proxy.select();
        proxy.update();

        // 保存JDK动态代理生成的代理类，类名保存为 UserServiceProxy
        // ProxyUtils.generateClassFile(userServiceImpl.getClass(), "UserServiceProxy");
    }
   ```

**Proxy.newProxyInstance**创建要求的参数：

ClassLoader 和 interfaces： 它们跟反射有关，Proxy类会根据目标类实现的interfaces来创建类（也就是被创建的代理类只有interfaces中的方法）。ClassLoader则负责将动态创建的字节码加载进来。

InvocationHandler：描述代理对象应该做的事。

**大概流程**：

![Alt text](imgJavaBasic/dynamicProxy.png)


**生成的代理类**：

```java
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.UndeclaredThrowableException;
import proxy.UserService;

public final class UserServiceProxy extends Proxy implements UserService {
    private static Method m1;
    private static Method m2;
    private static Method m4;
    private static Method m0;
    private static Method m3;

    public UserServiceProxy(InvocationHandler var1) throws  {
        super(var1);
    }

    public final boolean equals(Object var1) throws  {
        // 省略...
    }

    public final String toString() throws  {
        // 省略...
    }

    public final void select() throws  {
        try {
            super.h.invoke(this, m4, (Object[])null);
        } catch (RuntimeException | Error var2) {
            throw var2;
        } catch (Throwable var3) {
            throw new UndeclaredThrowableException(var3);
        }
    }

    public final int hashCode() throws  {
        // 省略...
    }

    public final void update() throws  {
        try {
            super.h.invoke(this, m3, (Object[])null);
        } catch (RuntimeException | Error var2) {
            throw var2;
        } catch (Throwable var3) {
            throw new UndeclaredThrowableException(var3);
        }
    }

    static {
        try {
            m1 = Class.forName("java.lang.Object").getMethod("equals", Class.forName("java.lang.Object"));
            m2 = Class.forName("java.lang.Object").getMethod("toString");
            m4 = Class.forName("proxy.UserService").getMethod("select");
            m0 = Class.forName("java.lang.Object").getMethod("hashCode");
            m3 = Class.forName("proxy.UserService").getMethod("update");
        } catch (NoSuchMethodException var2) {
            throw new NoSuchMethodError(var2.getMessage());
        } catch (ClassNotFoundException var3) {
            throw new NoClassDefFoundError(var3.getMessage());
        }
    }
}

作者：小旋锋
链接：https://juejin.cn/post/6844903744954433544
来源：稀土掘金
著作权归作者所有。商业转载请联系作者获得授权，非商业转载请注明出处。
```

**注意事项**

1. 代理对象是通过目标对象的接口来创建的，所以必须要有接口
2. 代理对象和目标对象都实现了相同接口，所以是兄弟关系

**原理讲解**

https://www.bilibili.com/video/BV1P44y1N7QG?p=36&spm_id_from=pageDriver&vd_source=9cddb128bdf59e171399ffe93da6d348

#### CGLIB动态代理

CGLIB是一个第三方包，它没有利用反射技术，而是利用ASM字节码生成框架来实现。

CGLib实现动态代理的原理是：直接对需要代理的类的字节码进行操作，生成这个类的一个子类，并重写了类的所有`可重写的方法（非final方法）`。在子类中采用方法拦截的技术拦截所有父类方法的调用，顺势织入横切逻辑。

所以其整体逻辑和JDK还是非常相似的，流程如下：(注意，我这里报错了，没有运行成功！！！但是逻辑和代码应该没问题，好像是包和jdk17不适配的问题)

1. 导入包
    ```
    <dependency>
        <groupId>cglib</groupId>
        <artifactId>cglib</artifactId>
        <version>3.3.0</version>
    </dependency>
    ```
2. 写目标类
   ```java
   public class UserDao {
        public void select(){
            System.out.println("select 查询");
        }

        public void update(){
            System.out.println("update 更新");
        }
    }
   ```

3. 写代理逻辑
    ```java
    import net.sf.cglib.proxy.MethodInterceptor;
    import net.sf.cglib.proxy.MethodProxy;
    import java.util.Date;

    import java.lang.reflect.Method;

    public class LogInterceptor implements MethodInterceptor {
        @Override
        public Object intercept(Object o, Method method, Object[] objects, MethodProxy methodProxy) throws Throwable {
            before();
            Object result = methodProxy.invokeSuper(o, objects);   // 注意这里是调用 invokeSuper 而不是 invoke，否则死循环，methodProxy.invokesuper执行的是原始类的方法，methodProxy.invoke执行的是子类(代理类)的方法
            after();
            return result;
        }
        private void before() {
            System.out.println(String.format("log start time [%s] ", new Date()));
        }
        private void after() {
            System.out.println(String.format("log end time [%s] ", new Date()));
        }
    }
    ```

4. 构建代理类
    ```java
    public static void main(String[] args) {
        Enhancer enhancer = new Enhancer();
        // 设置目标类
        enhancer.setSuperclass(UserDao.class);
        // 设置代理逻辑
        enhancer.setCallback(new LogInterceptor());
        // 获取代理类
        UserDao daoProxy = (UserDao)enhancer.create();
        daoProxy.select();
        daoProxy.update();
    }
    ```


相较于JDK动态代理，CGLIB的好处是：
1. 使用CGLib代理的类，不需要实现接口，因为CGLib生成的代理类是直接继承自需要被代理的类；（JDK是根据目标类实现的接口生成）
   
2. 它使用方法拦截，比使用java反射的JDK动态代理要快。

缺点是：

1. 第三方包，有时候会报错.....
2. 没有办法处理final方法

# 集合

## Collection集合

### 体系结构
![Alt text](imgJavaBasic/CollectionStructure.png)
注意：Collection也是有父类以及实现的接口的。

**List集合**：有序，可重复，有索引<br>
**Set集合**：无序，不重复，无索引

### Collection常用方法
````
public static void main(String[] args) throws Exception {
    Collection<String> c = new ArrayList<>();
    // 1. add
    c.add("e1");
    c.add("e2");
    c.add("e1");
    c.add("e4");
    System.out.println(c);

    // 2. size()
    System.out.println(c.size());

    // 3. isempty()
    System.out.println(c.isEmpty());

    // 4. contains(Object o)
    System.out.println(c.contains("e4"));

    // 5. remove(Object o)
    c.remove("e2");
    System.out.println(c);

    // 6. Object[] toArray() | E[] toArray(E[] e)
    Object[] objArr = c.toArray();
    String[] strArr = c.toArray(new String[c.size()]);
    // String[] strArr2 = (String[])c.toArray();   // Error: ClassCastException!
    System.out.println(Arrays.toString(strArr));

    // 7. addAll(Collection c)
    Collection<String> c2 = new ArrayList<>();
    c2.addAll(c);
    System.out.println(c2);

    // 8. clear()
    c.clear();
    System.out.println(c);

}
````

### Collection的遍历方式

下述使用的iterator，增强for循环，和forEach，都是因为Collection本身实现了Iterable<E>接口。

1. 迭代器
````
public static void iterate(){
    Collection<String> c = new ArrayList<>();
    c.add("E1"); c.add("E2"); c.add("E3");

    //1. create iterator
    Iterator<String> it = c.iterator();
    //2. use iterator
    while(it.hasNext()){
        System.out.println(it.next());
    }
}
````
注意：iterator可以看作指针，next()方法会取出元素并且让指针后移一位。

2. for 循环
````
public static void iterate(){
    Collection<String> c = new ArrayList<>();
    c.add("E1"); c.add("E2"); c.add("E3");

    // use for loop
    for(String e: c){
        System.out.println(e);
    }
}
````

3. Lambda表达式
````
public static void iterate(){
    Collection<String> c = new ArrayList<>();
    c.add("E1"); c.add("E2"); c.add("E3");

    // forEach + lambda
    c.forEach(s -> {
        System.out.println(s);
    });

    // 补充：原本形式
    c.forEach(new Consumer<String>() {
        public void accept(String s){
            System.out.println(s);
        }
    });
}
````

### Collection遍历时增删元素带来的问题

```
public static void main(String[] args) {
    LinkedList<Integer> list = new LinkedList<>();
    list.add(1);
    list.add(2);
    list.add(3);
    // 1. 增强for循环中增删collection会报错：ConcurrentModificationException
//        for (int li:list){
//            list.add(9);
//        }

    // 2.1 使用iterator和iterator.remove可以正常删除（iterator只有remove,没有add）
    // 2.2 使用iterator遍历，但是直接对list进行增改则会报错：ConcurrentModificationException
//        Iterator<Integer> iterator = list.iterator();
//        while (iterator.hasNext()) {
//            int element = iterator.next();
//            list.remove(element);
//        }

    // 3. 使用forEach时增删也会报错：ConcurrentModificationException
//        list.forEach(e->list.add(e));


    // 3.1 普通for循环中增删元素元素会立即修改list，从而导致list.size()实时改变进入死循环
    // 同理，list.remove(i)也会定位错目标
//        for (int i = 0; i < list.size(); i++) {
//            list.add(9);
//        }

    System.out.println(">>>>>>>>>>>>>");
    for (int li:list){
        System.out.println(li);
    }
}
```

其中增强for循环，forEach和iterator的问题是相同的：ConcurrentModificationException。其原因是在使用这三种方法遍历时，本质上都是通过iterator来操作list。而遍历是直接对collection本身进行修改，相当于iterator和main线程两者同时操作List，从而出现并发问题。

而for-i循环的问题更简单，对collection修改会立刻生效，导致collection.size()和索引i对应的值跟预期不同而已。

解决方法：
1. 创建另一个list来避免多线程操作同一个list
2. 使用JUC提供的CopyOnWriteList，其允许iterator和main线程同时修改

### Collections 工具类
````
public static void main(String[] args){
    List<String> names = new ArrayList<>();
    // 1. addAll(collection<? super T>, T...element)
    Collections.addAll(names, "meiz","cain","gala");
    System.out.println(names);

    // 2. shuffle(List)
    Collections.shuffle(names);
    System.out.println(names);

    // 3. sort(List)
    Collections.sort(names);
    System.out.println(names);
}
````
可以通过调用`Collections`来对数据进行操作。

## List集合 (Collection的子接口)
### List 特有方法
主要特点是可以通过索引获得，以及无需考虑数组长度。
````
public static void list(){
    List<String> ls = new ArrayList<>();
    ls.add("E1");ls.add("E2");

    // 1. add(index, element)
    ls.add(1, "mid");
    System.out.println(ls);

    // 2. element remove(index)
    System.out.println(ls.remove(1));
    System.out.println(ls);

    // 3. get(index)
    System.out.println(ls.get(1));
    System.out.println(ls);

    // 4. set(index, element)
    ls.set(1, "final");
    System.out.println(ls);
}
````

### 遍历方式
1. 迭代器
2. for循环
3. forEach + lambda

和Collection相同，这里不再赘述。

### ArrayList 
1. 基于数组实现
2. 特点：查询速度快；增删效率低

### LinkedList 
1. 基于双链表实现
2. 特点：查询速度慢；增删效率高

## Set集合 (Collection的子接口)
### 特有方法
和Collection大致相同，主要特点为无重复值以及无法通过索引取值。
### 底层原理
原理就是哈希表...不过jdk8版本后，哈希表的实现是：`数组+链表+红黑树`。当冲突的数量过多（链表长度大于64），则不再使用链表，而是使用红黑树。

Set判断重复的根据是hashCode和equals方法，所以当我们决定内容相同的对象否能在set中共存时，需要重写hashCode()和equals()。

LinkedHashSet: 它本质也是`数组+链表+红黑树`，但是它每个元素都添加了双链表机制来记录元素添加的顺序，从而实现`有序`（根据元素添加顺序来排序）。

TreeSet:内部由红黑树来实现，从而实现`可排序`（根据元素的值来排序）。对于自定义对象，必须定义排序方式才能使用Treeset。有两种定义排序方法的办法：

1. 自定义对象实现Comparable接口 
````
public class student implements Comparable<student>{
    int age;
    String name;
    @Override
    public int compareTo(student s) {
        // 返回正数，则是this大
        // 返回负数，则是this小
        // 返回0，相同
        return this.age-s.age;
    }
    
}
````

2. 调用TreeSet(Comparator)构造器来指定规则
````
public static void set(){
    Set<student> s = new TreeSet<>(new Comparator<student>() {
        @Override
        public int compare(student s1,student s2){
            return s1.age - s2.age;
        }
    });
    student s1 = new student(28, "gail");
    student s2 = new student(38, "cain");
    student s3 = new student(28, "none");
    s.add(s1); s.add(s2); s.add(s3);
    System.out.println(s);
}
````

注意：Treeset也会根据排序规则来删除重复值，例如上边我们用年龄来排序，那么年龄相同的对象则被认为是相同的，并且不能共存。

## Map 集合
Map集合和Collection集合是并列存在的，Map集合的元素都是`键值对`的形式，所以也被称为`双列集合`。

注意：Map中是通过Key来判断每一个元素，Value只是附属。而Map中的Key遵循Set集合的特点，是无序，不重复，无索引的。

### Map体系
![Alt text](imgJavaBasic/MapStructure.png)

### Map常用方法
````
public static void main(String[] args) {
    Map<String,Integer> m = new HashMap<>();
    // 1. put(key,value)
    m.put("cain",11); m.put("cain", 13);
    m.put("gala", 14);m.put("loli", 11);
    System.out.println(m);

    // 2. size()
    System.out.println(m.size());

    // 3. isEmpty()
    System.out.println(m.isEmpty());

    // 4. value get(key)
    int age = m.get("gala");
    System.out.println(age);

    // 5. value remove(key)
    m.remove("loli");
    System.out.println(m);

    // 6. containsKey()
    System.out.println(m.containsKey("cain"));

    // 7. containsValue
    System.out.println(m.containsValue(13));

    // 8. Set<K> KeySet()
    Set<String> keys = m.keySet();
    System.out.println(keys);

    // 9. Collection<V> values()
    Collection<Integer> values = m.values();
    System.out.println(values);

    // 10. putAll(Map<K,V>)
    Map<String,Integer> m2 = new HashMap<>();
    m2.put("loli", 13);m2.put("tet", 44);
    m.putAll(m2);
    System.out.println(m);
}
````

### Map遍历方式
1. 拿键找值
````
public static void main(String[] args) {
    Map<String,Integer> m = new HashMap<>();
    m.put("cain",11); m.put("cain", 13);
    m.put("gala", 14);m.put("loli", 11);
    System.out.println(m);

    Set<String> keys = m.keySet();
    for(String key:keys){
        int value = m.get(key);
        System.out.println("Key: "+key+" Value: "+value);
    }
}
````

2. EntrySet
````
public static void main(String[] args) {
    Map<String,Integer> m = new HashMap<>();
    m.put("cain",11); m.put("cain", 13);
    m.put("gala", 14);m.put("loli", 11);
    System.out.println(m);

    Set<Map.Entry<String,Integer>> es = m.entrySet();
    for(Map.Entry<String,Integer> e : es){
        String key = e.getKey();
        int value = e.getValue();
        System.out.println(key+"---->"+value);
    }
}
````

3. Lambda
````
public static void main(String[] args) {
    Map<String,Integer> m = new HashMap<>();
    m.put("cain",11); m.put("cain", 13);
    m.put("gala", 14);m.put("loli", 11);
    System.out.println(m);

    m.forEach((k,v)->{
        System.out.println(k+"--->"+v);
    });
}
````

### 各类的底层实现
**HashMap**

HashMap底层实现与HashSet相同，实际上，HashSet本身就是用HashMap实现的。所以它底层结构也是`数组+链表+红黑树`。

**LinkedHashMap**

LinkedHashMap与LinkedHashSet相同，LinkedHashSet也是依靠LinkedHashMap实现的。

**TreeMap**

TreeMap与TreeSet相同，TreeSet也是依靠TreeMap实现的。


## Stream
Stream是一个接口，提供了便于`链式编程`和`lambda表达式`来处理数据的方法。它是JKD8的新特性。

注意：一个流只能使用一次。

1. 获取stream对象
 ````
public static void main(String[] args) throws Exception {
    // 1. Collection 获取Stream
    Collection<String> names = new ArrayList<String>();
    Collections.addAll(names,"cain","cill","Bob"); 
    Stream<String> s1 = names.stream();
    s1.forEach(e->System.out.println(e));

    // 2. Map 获取Stream
    Map<String,Double> housePrice = new HashMap<>();
    housePrice.put("QuarryBay", 20000d);
    housePrice.put("North", 15000.5d);
    Set<Map.Entry<String,Double>> houPriSet = housePrice.entrySet();
    Stream<Map.Entry<String,Double>> s2 = houPriSet.stream();
    s2.forEach(e -> System.out.println(e.getKey()+"->"+e.getValue()));

    // 3. Array获取Stream
    Integer[] nums = {11,22,33};
    Stream<Integer> s3 = Arrays.stream(nums);
    s3.forEach(e->System.out.println(e));
    Stream<Integer> s4 = Stream.of(nums);
    s4.forEach(e->System.out.println(e));
}
````

2. 常见Stream中间方法
    
    中间方法是指`会返回Stream流`的方法，从而能够继续链式编程。
````
public static void main(String[] args) throws Exception {
    // 1. concat
    Stream<Integer> s1 = Stream.of(11,22,33);
    Stream<Integer> s2 = Stream.of(11,12,13);
    Stream<Integer> s = Stream.concat(s1, s2);

    // 2. filter + sorted
    s.filter(e->e>20).sorted().forEach(System.out::println);

    // 3. sorted
    s.sorted((e1,e2)->e2-e1).forEach(System.out::println);

    // 4. limit
    s.limit(3).forEach(System.out::println);

    // 5. distinct
    s.distinct().forEach(System.out::println);

    // 6. skip()
    s.sorted().skip(3).forEach(System.out::println);

    // 7. map
    s.map(e->e+100).forEach(System.out::println);
}
````

3. Stream的终结方法

    终结方法是指`不返回Strem流`的方法，从而结束链式编程。

````
public static void main(String[] args) throws Exception {
    Stream<Integer> s1 = Stream.of(11,22,33);
    //1. foreach
    //2. count
    System.out.println(s1.count());
    //3. min
    System.out.println(s1.min((e1,e2)->e1-e2));
    //4.max
    System.out.println(s1.max((e1,e2)->e1-e2));
    //5. collect
    List<Integer>nums = s1.collect(Collectors.toList());
    System.out.println(nums);
}
````

# 异常

## 异常是什么
异常算是储存异常信息的一个类吧，它的作用是通知上层代码或者运行时有错误发生。例如`void func()`这种无返回值的函数，想要通知调用者函数内部发生的错误，就需要构造异常类并将其抛出。

## 异常的体系
![Alt text](imgJavaBasic/JavaExpectionStructure.png)

如图，异常可主要分为运行时异常和编译时异常。运行时异常编译器不会检查，但是编译时异常会被检查，导致程序无法编译。

## 异常的处理
由于编译时异常会导致编译不通过，这里有两种方式解决。

1. Try Catch语句
````
try{
    //会抛出异常的代码
}catch(异常类型1){
    //处理异常
}catch(异常类型2){
    //处理异常
}
````
处理异常一般也很简单，只要合理的记录异常已经反馈信息就可以了。

注意：try-catch语句旨在处理异常，所以有catch后，认为异常已被处理，程序也不再自动中止，try-catch后的代码也会被执行！

2. 继续将异常抛出，期待上层程序解决
````
static void main(String[] args) throws 异常1，异常2...{

}
````
main程序并非最上层的程序，其由JVM调用，JVM会提供简单的try-catch处理异常。

## 构建和使用异常
根据异常结构图，我们可以构建运行时异常和编译时异常，分别继承`RuntimeException`和`Exception`。

1. 运行时异常

创建异常类：
````java
public class IllegleAgeRuntimeException extends RuntimeException{
    
}
````
这里也可以重写构造方法来自定义如何处理异常信息。

使用异常类：
````
public static void main(String[] args){
    System.out.println("Hello, World!");
    storeAge(-1);
}

public static void storeAge(int age){
    if(age>0 && age<100){
        System.out.println("Success store age: "+age);
        return;
    }else if(age <0){
        // test runtime error
        System.out.println("Error! Age: "+age+" is less than 0");
        throw new IllegleAgeRuntimeException();
        // Attention: code below here is unreachable!
    }
}
````
注意：1. 运行时异常并不严格，*产生异常类的方法*不需要`throws`异常信息，调用*产生异常类方法*的代码也不需要放到`try-catch`中。 2.`throw` 之后的代码是不被执行的！

2. 编译时异常

创建异常类

````
public class TooLargeAgeException extends Exception{
    public TooLargeAgeException(String message){
        super(message);
        System.out.println("age is too large!");
    }  
}
````

使用异常类
````
public static void main(String[] args){
    try {
        storeAge(200);
    } catch (Exception e) {
        // TODO: handle exception
    }
    System.out.println("end");
}

public static void storeAge(int age) throws TooLargeAgeException{
    if(age>0 && age<100){
        System.out.println("Success store age: "+age);
        return;
    }else if(age > 100){
        // test runtime error
        System.out.println("Error! Age: "+age+" is large than 100");
        throw new TooLargeAgeException("error msg");
    }
}
````
注意：1.产生异常的方法现在必须在方法名出`throws`出来异常（throws != throw） 2.调用有throws关键字方法的代码块需要`处理异常`（用上述的两种方法）

## try-catch-finally 的具体分析

```java
public class ExceptionTest {
    public static void main(String[] args) {
        test4();
    }

    // 1.两种异常区别
    public static void test1() {
        // 检查性异常必须被处理
//        throw new Exception("checked exception");

        // 运行时异常无需被处理
        throw new RuntimeException("runtime exception");
    }

    // 2. 抛出异常后的代码不被执行，并且编译不通过
    public static void test2() {
        throw new RuntimeException("runtime exception");
//        System.out.println("command after try-catch ");
    }

    // 3. catch中抛出异常，则catch后代码不被执行并且编译不通过
    public static void test3() {
        System.out.println("command before try-catch ");
        try {
            throw new Exception("exception happened");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
//        System.out.println("command after try-catch ");
    }

    // 4. catch中处理异常，则catch后代码正常执行
    public static void test4() {
        System.out.println("command before try-catch ");
        try {
            exceptionMethod();
        } catch (Exception e) {
            e.printStackTrace();
        }
        System.out.println("command after try-catch ");
    }

    // 5. try中发生异常，则异常后代码不执行
    public static void test5() {
        try {
            System.out.println("before exception ");
            exceptionMethod();
            System.out.println("after exception ");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 6. try中发生异常，则异常后代码是否报错
    public static void test6() {
        try {
            System.out.println("before exception ");
            exceptionMethod();                          // 后续代码不报错：因为该方法不一定发生异常
//            throw new Exception("some exception");     // 后续代码报错：因为该方法一定发生异常
            System.out.println("after exception ");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    // 7. try中有异常必须加catch；无异常可以加finally；但是不可以只用try，不跟catch或finally
    public static void test7() {
        try {
            System.out.println("before exception ");
//            throw new Exception("aa");
        } finally {

        }
    }

    public static void exceptionMethod() throws Exception{
        throw new Exception("exception in method");
    }
}
```

## 语法糖

### try-with-resources

```java
public static void testTryWithResources() {
    // 传统写法
    BufferedReader br1 = null;
    try {
        br1 = new BufferedReader(new FileReader("test.txt"));
        String line = br1.readLine();
        System.out.println(line);
    } catch (IOException e) {
        e.printStackTrace();
    } finally {
        if (br1 != null) {
            try {
                br1.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    // try-with-resources写法
    try (BufferedReader br2 = new BufferedReader(new FileReader("test.txt"))) {
        String line = br2.readLine();
        System.out.println(line);
    } catch (IOException e) {
        e.printStackTrace();
    }
}
```

将`try(资源声明)`中的资源会在try代码块结束后自动关闭，无需在finally中手动关闭资源。资源必须实现`AutoCloseable`接口。

# IO

## 字符集
### ASCII字符集
ASCII (American Standard Code for Information Interchange): 包括了英文字母，符号等，使用1个字节来存储信息。

### GBK
GDK（汉字内拓展码规范）：GBK用两个字节来表示汉字，但同时兼容ASCII，并用一个字节编码英文和字符。由于ASCII都是0开头，GDK都是1开头，所以不同长度的字符不会有影响。

### UTF8
UFT8是Unicode字符集的一种编码方案。Unicode是‘万国集’，即可以表示所有的语言。

UTF-8采用变长编码形式，字符可能被编码为：1，2，3，4个字节。区分字节长度的格式为：

![Alt text](imgJavaBasic/utf.png)

其中英文和字符占一字节（与ASCII兼容），中文占三字节。

### 编码和解码
````
public static void main(String[] args) throws Exception {
    String test = new String("abc曹宇巍");

    // 使用默认字符集进行编码
    byte[] encodedBytes = test.getBytes();
    System.out.println(Arrays.toString(encodedBytes));

    // 使用默认字符集进行解码
    String decodedString = new String(encodedBytes);
    System.out.println(decodedString);

    // 使用指定字符集进行编码
    byte[] encodedBytes2 = test.getBytes("Utf-8");
    System.out.println(Arrays.toString(encodedBytes2));

    // 使用指定字符集解码
    String decodedString2 = new String(encodedBytes2, "GBK");
    System.out.println(decodedString2);
}
````

## File与IO流
File是java.io包下的类，用于代表当前操作系统中的文件。我们可以用它查看和修改文件，但是无法查看或修改文件的内容。如需修改文件内容，则需要IO流。

所以IO流也被认为是`数据传输和存储`的解决方案。

## IO流
IO 可以根据输入，输出，字符流（纯文本文件）和字节流（二进制文件）分为四大类。

![Alt text](imgJavaBasic/IO.png)

其中判断是否为纯文本文件的一种方式为：能用windows的记事本打开并读懂。

### 字节流

````
public static void main(String[] args) throws Exception {
    File file = new File("bin\\text.txt");
    // 输入输出流
    FileInputStream is = new FileInputStream(file);
    FileOutputStream os = new FileOutputStream("copy.txt");

    // read() 每次读取一个字节，读到底返回-1。
    // 无法处理中文，因为占据多个字节
    // int b;
    // while ((b = is.read()) != -1) {
    //     System.out.println((char) b);
    // }

    // read(byte[]) 根据buffer大小读取
    int len;
    byte[] buffer = new byte[3];
    while ((len = is.read(buffer)) != -1) {
        os.write(buffer,0,len);
    }

    is.close();
    os.close();
}
````

### 字符流
字符流和字节流用法差不多，但是字节流是每次读取一个byte，而字符流是每次读取一个字符。但是由于编码问题字符流经常无法`正确判断出一个字符并读取`，而且读取字符意义也不大，这里不再介绍。

### IO流的层级
上述的FileInputStream或FileReader可以被认为是基本流，因为它们只提供了最基本的功能。实际上对基本流进行包装来提供更强大的功能。

![Alt text](imgJavaBasic/IOTree.png)

例如BufferedInputStream就是提供了缓存区，来提高IO效率（但是我觉得基本流应该也是有缓存区的）。以及InputStreamReader可以包装FileInputStream然后指明编码方式来解决编码不一致的问题。

### 其他流
上述的IO流说白了只涉及三个东西：字节，编码和缓存。

但是有个特殊流：DataInpuStream（数据输入流）来存储和读取java的数据。它可以存储java的数据类型和值。注意：它用于java读写数据的，所以不遵守编码规则来让数据具备可读性。

而数据输入输出流中，还有个特殊情况：对象（类）。对于对象数据，需要先进行序列化，然后用ObjectInputStream类来存储和读取。注意：对象要序列化需要实现Serializable接口，并可以通过transient关键字指明不参与序列号的成员变量。

### 资源释放
资源释放有点想释放锁，例如我没有释放文件a，那么在程序运行中，其他程序想要更改文件a是不被允许的。

为了保证程序释放，往往使用try-catch-finally块。

#### try-catch-finally
````
public static void main(String[] args){
    FileInputStream is = null;
    try{
        is = new FileInputStream("bin\\text.txt");
        is.read();
    }catch(Exception e){
        e.printStackTrace();
    }finally{
        try {
            if(is != null) is.close();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
````
其中第一个try-catch是确保程序最终释放资源，内部的try-catch是处理资源释放时可能产生的异常。

#### try-catch-resource
由于try-catch-finally代码比较臃肿，提出了try-catch-resource,专门处理资源的释放。

语法：try(定义资源){...} catch(异常){...}

````
public static void main(String[] args){
    try(FileInputStream is = new FileInputStream("bin\\text.txt");){
        is.read();
    }catch(Exception e){
        e.printStackTrace();
    }
}
````

# 多线程

## 进程和线程

推荐视频：https://www.youtube.com/watch?v=e3JQOgKw9BA

进程是资源分配的最小单位，线程是CPU调度的最小单位

在java中，Thread指的是线程，一个JVM才是一个进程：
* 进程中有堆，栈，方法区等
* 线程有自己的栈，但是它们是共享堆和方法区的

## 线程创建

### 继承Thread类
为了创建线程，我们可以创建一个类来基础java.lang.Thread类，并重写run()方法来指定线程要执行的任务。

````
public class PrintThread extends Thread{
    @Override
    public void run(){
        for (int i = 0; i < 5; i++) {
            System.out.println("Print thread run:"+i);
        }
    }
}
````

之后在main方法中，只需要创建该类并执行start()方法即可。（注意不是run方法）
````
public static void main(String[] args) throws Exception {
    Thread t1 = new PrintThread();
    t1.start();

    for (int i = 0; i < 5; i++) {
        System.out.println("main run:"+i);
    }
}
````

缺点：继承了Thread类就无法继承其它类了。

### 实现Runnable接口
另一种方法是创建一个类实现java.lang.Runnable接口，从而成为一个任务类。在该类中重载Runnable接口的run方法，并在其中指定线程要做的事情。
````
public class Thread2 implements Runnable{
    @Override
    public void run(){
        for (int i = 0; i < 5; i++) {
            System.out.println("Thread2: "+i);
        }
    }
}
````

在main函数中，则可以创建任务类并且用其来构造Thread对象。
````
public static void main(String[] args) throws Exception {
    Thread2 task = new Thread2();
    Thread t2 = new Thread(task);
    t2.start();

    for (int i = 0; i < 5; i++) {
        System.out.println("main run:"+i);
    }
}
````

要注意的是：任务类并不是线程类，只是构造线程类的参数。

### 实现Callable接口
前两种方法都是无返回值的，如果需要线程的返回值，则可以使用这种方法。

首先，创造一个类实现java.util.concurrent.Callable接口，重载它的call方法并在其中指定线程要执行的任务和返回值。</br>注意，Callable的泛型等同于call函数返回值的类型。

````
public class Thread3 implements Callable<String>{
    private int n;
    public Thread3(int n){
        this.n = n;
    }
    @Override
    public String call(){
        int sum = 0;
        for (int i = 0; i < n; i++) {
            System.out.println("Thread3: "+i);
            sum += i;
        }
        return "Sum of 1 to "+n+" is "+sum;
    }
}
````

然后在main函数中，将实现callable的类封装成FutureWrok类。这个FutureWork类实现了Runnable接口，所有将它交给Thread类来构建线程。

返回值则是用FutureWork的get方法来获得。注意，该方法为了获取线程的返回值，它可能会阻塞main线程来等待Futurework的线程执行完。
````
public static void main(String[] args) throws Exception {
    Callable<String> call = new Thread3(5);
    FutureTask<String> f1 = new FutureTask<>(call);
    Thread t = new Thread(f1);
    t.start();

    String rs = f1.get();
    System.out.println(rs);
}
````

## Thread类常见方法
````
public static void main(String[] args) throws Exception {
    // 1. getName 获取线程的名字
    // 2. setName(String) 为线程设置名字
    Thread t1 = new Thread(()->{
        System.out.println("Thread is running");
    });
    t1.start();
    System.out.println(t1.getName());
    t1.setName("First thread");
    System.out.println(t1.getName());

    // 3. currentThread() 获取当前程序的线程
    Thread t2 = new Thread(()->{
        Thread cur = Thread.currentThread();
        cur.setName("Second Thread");
        String name = cur.getName();
        System.out.println(name+" is running");
    });
    t2.start();

    // 4. Thread(Stirng name) 在构造函数中传递线程名字
    Thread t3 = new Thread(()->{
        System.out.println("Thread is running");
    }, "Third Thread");
    System.out.println(t3.getName());

    // 5. sleep() 休眠
    Thread.sleep(5000);
    System.out.println("Wake up!");

    // 6. join() 等待该线程结束
    Thread t4 = new Thread(()->{
        for (int i = 0; i < 5; i++) {
            System.out.println("Thread is running: "+i);        
        }
    });
    t4.start();
    t4.join();
    for (int i = 0; i < 5; i++) {
        System.out.println("main:"+i);
    }
}
````

## 线程安全问题
多个线程同时访问和更改资源，可能出现问题。

解决方法：通过加锁来保证线程同步，也就是确保线程会有序地来访问资源。

### 同步代码块
语法： 
````
synchronized(同步锁){
    操作资源代码块
}
````
例子：

资源类
````
public class Account {
    private String name;
    private int money;
    public Account(String name, int money) {
        this.name = name;
        this.money = money;
    }

    public void fetch(int money) throws InterruptedException{
        synchronized(this){
            if(money > this.money){
            System.out.println(name+" has no enough balance");
            }else{
                System.out.println(name+" fetched successfully");
                Thread.sleep(1000);
                this.money -= money;
                System.out.println(name+" remains "+this.money);
            }
        }
    } 
}
````
线程类
````
public class myThread extends Thread{
    private Account account;
    public myThread(Account acc){
        account = acc;
    }
    @Override
    public void run(){
        try {
            account.fetch(10000);
        } catch (InterruptedException e) {
            // TODO Auto-generated catch block
            e.printStackTrace();
        }
    }
}
````
主函数
````
public static void main(String[] args) throws Exception {
    Account acc1 = new Account("HKBC-100", 10000);
    myThread t1 = new myThread(acc1);
    myThread t2 = new myThread(acc1);
    t1.start();t2.start();
    Account acc2 = new Account("HKBC-101", 10000);
    myThread t3 = new myThread(acc2);
    myThread t4 = new myThread(acc2);
    t3.start();t4.start();
}
````

注意： 同步锁可以为任意对象，例如字符串变量，常量等。为了实现锁功能，该对象应为唯一变量。但多个资源理论上应该有多个锁，所以建议资源类的实例方法中使用`this`作为锁，静态方法中使用`类名.class`作为锁。

### 同步方法
语法： 在需要同步的方法前加synchronized关键字。这种方法其实也是有隐含锁的，实例方法默认this为锁，静态方法默认类名.class为锁。

````
public synchronized void fetch(int money) throws InterruptedException{
    if(money > this.money){
    System.out.println(name+" has no enough balance");
    }else{
        System.out.println(name+" fetched successfully");
        Thread.sleep(1000);
        this.money -= money;
        System.out.println(name+" remains "+this.money);
    }
}
````

### Lock锁
程序员自己创建锁，并且自己实现加锁和解锁功能。

我们可以使用ReentrantLock类来创建锁对象，该类实现了Lock接口。通常每个实现类都有一个ReentrantLock对象作为成员变量，来确保每个类都有自己的锁。

````
public class Account {
    private String name;
    private int money;
    private final Lock lk = new ReentrantLock();
    
    public Account(String name, int money) {
        this.name = name;
        this.money = money;
    }

    public void fetch(int money) throws InterruptedException{
        lk.lock();
        if(money > this.money){
            System.out.println(name+" has no enough balance");
        }else{
            System.out.println(name+" fetched successfully");
            Thread.sleep(1000);
            this.money -= money;
            System.out.println(name+" remains "+this.money);
        }
        lk.unlock();
    } 
}
````
注意：程序有可能出现异常，而为了保证锁能够被释放，常常把被加锁的代码放到try-catch中，然后将释放锁的代码放入finally中。

## Volatile

Volatiel关键字是为了保证变量`可见性`：

> 一个线程修改了共享变量值，而另一个线程却看不到

示例代码：

```
public class TestVolatile {
    private static volatile boolean stop = false;

    public static void main(String[] args) {
        // Thread-A
        new Thread("Thread A") {
            @Override
            public void run() {
                while (!stop) {
                }
                System.out.println(Thread.currentThread() + " stopped");
            }
        }.start();

        // Thread-main
        try {
            Thread.sleep(1000);
            System.out.println(Thread.currentThread() + " after 1 seconds");
        } catch (InterruptedException e) {
            e.printStackTrace();
        }
        stop = true;
    }
}
```

## 线程通信
在某些场景下，我们可能不希望简单的竞争条件，而是线程相互协调，这就需要进行线程通信。

在Object类中有wait()和notify()/notifyAll()方法来帮助实现线程通信。不过只有线程锁调用wait()和notify()方法才有意义，因为只有它知道有哪些线程。

wait()方法会让当前线程睡眠并释放锁，等待被唤醒。
notify()会唤醒睡眠的线程

例子：厨师生产包子，消费者吃包子，但是两者是通过通信来相互协调。

包子类
````
public class Hamburg {
    private List<String> hams = new LinkedList<>();

    public synchronized void make() {
        try {
            String name = Thread.currentThread().getName();
            while (true) {
                if (hams.size() == 0) {
                    System.out.println(name + " make one hamburg!");
                    Thread.sleep(1000);
                    hams.add("one");
                    this.notifyAll();
                    this.wait();
                } else {
                    this.notifyAll();
                    this.wait();
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public synchronized void eat() {
        try {
            String name = Thread.currentThread().getName();
            while (true) {
                if (hams.size() > 0) {
                    System.out.println(name + " eat one ham!");
                    hams.clear();
                    this.notifyAll();
                    this.wait();
                } else {
                    this.notifyAll();
                    this.wait();
                }
            }
        } catch (Exception e) {
            // TODO: handle exception
        }
    }
}
````

主函数
````
public static void main(String[] args) throws Exception {
    Hamburg hams = new Hamburg();

    new Thread(() -> {
        hams.make();
    }, "cooker1").start();

    new Thread(() -> {
        hams.make();
    }, "cooker2").start();

    new Thread(() -> {
        hams.eat();
    }, "consumer1").start();

    new Thread(() -> {
        hams.eat();
    }, "consumer2").start();
}
````

## 线程池
旨在复用线程，节省计算机资源

线程池接口：ExecutorService；
</br>常用实现类：ThreadPoolExecutor。

### ThreadPoolExecutro

参考连接：https://docs.oracle.com/javase/8/docs/api/

````
ExecutorService pool = new ThreadPoolExecutor(
            3, 5, 1, TimeUnit.MINUTES,
            new ArrayBlockingQueue<>(4),
            Executors.defaultThreadFactory(), 
            new ThreadPoolExecutor.DiscardPolicy());

// 处理Runnable任务
Runnable task1 = new MyRunnable();
pool.execute(task1);    // core thread
pool.execute(task1);    // core thread
pool.execute(task1);    // queue
pool.execute(task1);    // queue
pool.execute(task1);    // queue
pool.execute(task1);    // tempory thread
pool.execute(task1);    // tempory thread
pool.execute(task1);    // discard

// 处理Callable任务
MyCallable task2 = new MyCallable(10);
Future<Integer> res = pool.submit(task2);
System.out.println(res.get());

// 结束线程池
pool.shutdown();    

pool.shutdown();    
````

### Executors
底层通过ThreadPoolExecutor实现
````
ExecutorService pool2 = Executors.newFixedThreadPool(3);
````

# 网络

## 基本通信架构
通信架构主要可以分为Client-Server(CS)和Browser-Server(BS)架构，其中CS中的客户端会负责一些功能，但BS架构会将所有功能放到Server中。

## IP地址
JAVA有InetAddress类来代表IP地址

````
public static void main(String[] args) throws Exception {
    // 1. 获取自己IP地址对象
    InetAddress localIP = InetAddress.getLocalHost();
    System.out.println(localIP.getHostName());
    System.out.println(localIP.getHostAddress());

    // 2. 通过域名获取IP
    InetAddress ip = InetAddress.getByName("www.google.com");
    System.out.println(ip.getHostName());
    System.out.println(ip.getHostAddress());

    // 3. 查看IP地址是否可达
    System.out.println(ip.isReachable(5000));
}
````

## 端口号
周知端口号：0-1023<br>
注册端口号：1024-49151<br>
动态端口号：49152-65535

## UDP
UPD是无连接，不可靠的</br>
java中提供了java.net.DatagramSocket来实现通信

client:
````
public static void main(String[] args) throws Exception {
    // 1. 创建socket
    // 可指定端口号，没有指定则自动分配
    DatagramSocket sock = new DatagramSocket();

    // 2. 创建数据类
    // 在数据类中指定接收端的ip地址和端口号
    byte[] data = "hello world".getBytes();
    DatagramPacket packet = new DatagramPacket(data, data.length, InetAddress.getLocalHost(), 6666);

    // 3. 发送数据
    sock.send(packet);

    // 4. 关闭端口
    sock.close();
}
````

server:
````
public static void main(String[] args) throws Exception {
    // 绑定接听端口
    DatagramSocket sock = new DatagramSocket(6666);

    // 创建DatagramPacket接受数据
    byte data[] = new byte[1024];
    DatagramPacket packet = new DatagramPacket(data, data.length);

    // 接收数据
    sock.receive(packet);

    // 查看数据
    String msg = new String(data,0,packet.getLength());
    System.out.println(msg);

    // 查看发送者信息
    System.out.println(packet.getAddress());
    System.out.println(packet.getPort());
}
````

## TCP
tcp可靠，面向连接。</br>
java提供了java.net.Socket类和java.net.ServerSocket来实现TCP.

client:
````
public static void main(String[] args) throws Exception {
    // 1. 创建socket并指定服务端IP和port
    Socket socket = new Socket(InetAddress.getLocalHost(), 6666);

    // 2. 获取输出流
    OutputStream os = socket.getOutputStream();
    //将输出流封装为Dataoutputsetream, 这步可有可无
    DataOutputStream dos = new DataOutputStream(os);   
    
    // 3. 获取用户输入并发送
    Scanner sc = new Scanner(System.in);
    while (true) {
        // 获取用户输入
        System.out.println("please input (exit to quit): ");
        String msg = sc.nextLine();
        if(msg.equals("exit")){
            break;
        }

        // 发送信息
        dos.writeUTF(msg);
    }
    System.out.println("client end.");

    // 释放资源
    dos.close();
    socket.close();
}
````

server:
````
public static void main(String[] args) throws Exception {
    // 1. 创建监听socket,并绑定端口号
    ServerSocket listenSocket = new ServerSocket(6666);

    // 2. 等待连接，如有连接创建socket与其交流
    // 对于创建的socket，创建线程处理任务来保证listenSocket可以一直监听
    while (true) {
        Socket socket = listenSocket.accept();
        ServerSocketThread thread = new ServerSocketThread(socket);
        thread.start();
    }
}
````

server thread:
````
public class ServerSocketThread extends Thread {
    private Socket socket;

    public ServerSocketThread(Socket socket) {
        this.socket = socket;
    }

    @Override
    public void run() {
        try {
            // 接收消息
            // 拿到输入流并封装
            InputStream is = socket.getInputStream();
            DataInputStream dis = new DataInputStream(is);
            // 输出消息
            while (true) {
                // 如果客户端关闭，dis.readUTF会出现异常
                try {
                    System.out.println(dis.readUTF());
                } catch (Exception e) {
                    System.out.println(socket.getRemoteSocketAddress() + " closed");
                    break;
                }
            }
            // 释放资源
            dis.close();
            socket.close();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
````
