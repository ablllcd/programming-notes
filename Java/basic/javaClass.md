# 类的三大特性

类的特性为：封装，继承和多态。其中多态稍微复杂一点，其表现形式为类方法的重写和父类引用子类。

# 可访问性 vs 作用域

## 两个概念

* **作用域（Scope，JLS 6.3）**：这个名字在这一行指向谁 —— 名字解析问题。
* **可访问性（Accessibility，JLS 6.6）**：指向的那个成员准不准用 —— 权限问题。

编译器先解析名字，再查权限，所以报错分两类。看例子最清楚。

### 例 1：作用域过了，可访问性被拒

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

### 例 2：作用域就没过

```java
void f() {
    if (true) {
        int x = 1;
    }
    System.out.println(x);          // error: cannot find symbol: x
}
```

`x` 只在块内是名字，块外这个名字根本不存在，谈不上权限。

### 例 3：protected 的报错属于哪一类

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

### 例 4：反直觉——「类外不可访问」不是规则

```java
class Outer {
    private int v = 1;
    class Inner {
        int get() { return v; }     // ok：Outer 和 Inner 同属一个 nest
    }
}
```

权限只认 JLS 6.6 的条文，不认「外面/里面」的直觉。

## 作用域：代码里在哪能写出这个名字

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

## 可访问性：四个修饰符的边界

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

### 判断流程：位置 + 引用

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

### 类本身只有两种修饰

* 顶层类：`public` 或什么都不写（包私有），没有 `private` / `protected`。
* 嵌套类：四个修饰符都可以。

### 写代码时的三条

1. 局部变量只活在自己那个 `{}` 里，要跨块就把它提到共同的上一层块。
2. 字段和方法在整个类体内随便用，只有跨类才需要对象。
3. 跨类访问先问两句：同包吗？是子类吗？再查上表。

## 怎么一眼判断

看报错：`cannot find symbol` 是作用域；`has private access` / `has protected access` / `is not public` 是可访问性。

一句话：**作用域决定名字指向谁，可访问性决定能不能碰它**，两者都在编译期，与运行时对象无关。

# 静态变量

静态变量属于类变量，其内存在类加载时决定，赋值也是在类加载时完成。

## 静态变量的访问和创建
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

# 泛型

泛型是指类型也当作参数传递给类，接口或者方法，从而在运行时决定其类型。

## 三种泛型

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

## 泛型的上下限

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

# 接口

详见： https://www.runoob.com/java/java-interfaces.html

# Package

Package是Java中用来组织类和接口的一种机制。Package可以防止命名冲突，并且可以控制访问权限，还能提高代码的可维护性。

## Package的作用
1. 命名空间管理：Package提供了一个命名空间，允许开发者在不同的Package中使用相同的类名而不会发生冲突。
2. 访问控制：Package可以控制类和接口的访问权限。使用不同的访问修饰符（如public、protected、default和private）可以限制类成员的可见性。
3. 代码组织：Package帮助开发者将相关的类和接口组织在一起，便于管理和维护代码。

## 如何创建Package
1. 声明Package：在Java源文件的第一行使用`package`关键字声明Package名称。例如：
   ```java
   package com.example.myapp.utilities;
   ```

2. 创建目录结构：根据Package名称创建相应的目录结构。例如，上述Package名称对应的目录结构为`com/example/myapp/utilities/`。

3. 将Java源文件放入相应的目录中。

## Package的声明和使用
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